package com.example.mygamebooster

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.net.InetSocketAddress
import java.net.Socket

private val BgDark = Color(0xFF0B0F19)
private val CardDark = Color(0xFF151C2C)
private val AccentCyan = Color(0xFF00E5FF)
private val AccentPurple = Color(0xFF7C4DFF)
private val GoodGreen = Color(0xFF00E676)
private val WarmAmber = Color(0xFFFFC107)
private val HotRed = Color(0xFFFF5252)
private val TextPrimary = Color(0xFFF3F6FC)
private val TextMuted = Color(0xFF9AA5B8)

private const val PREFS_NAME = "my_game_booster_prefs"
private const val KEY_GAMES = "saved_games"
private const val KEY_STOP_APPS = "apps_to_force_stop"
private const val KEY_ENABLE_DND = "enable_dnd"
private const val KEY_ENABLE_90HZ = "enable_90hz"
private const val KEY_ENABLE_GAME_MODE = "enable_game_mode"
private const val KEY_BOOST_VOLUME = "boost_volume"
private const val KEY_GAME_NOTE_PREFIX = "note_"
private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
private const val SHIZUKU_REQ_CODE = 1001

data class AppEntry(
    val label: String,
    val packageName: String
)

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY
}

data class SystemStats(
    val ramUsedMb: Long = 0,
    val ramTotalMb: Long = 1,
    val storageFreeGb: Float = 0f,
    val storageTotalGb: Float = 1f,
    val batteryPercent: Int = 0,
    val tempCelsius: Float = 0f,
    val pingMs: Int? = null
)

class MainActivity : ComponentActivity() {

    private var shizukuTick by mutableIntStateOf(0)

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        shizukuTick++
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Shizuku Ready! Real Force-Stop enabled.", Toast.LENGTH_SHORT).show()
        }
    }

    private val binderListener = Shizuku.OnBinderReceivedListener { shizukuTick++ }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { shizukuTick++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            Shizuku.addRequestPermissionResultListener(permissionListener)
            Shizuku.addBinderReceivedListener(binderListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        } catch (_: Throwable) {
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AccentCyan,
                    secondary = AccentPurple,
                    background = BgDark,
                    surface = CardDark,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = BgDark) {
                    GameBoosterScreen(shizukuRefreshTrigger = shizukuTick)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        shizukuTick++
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            Shizuku.removeRequestPermissionResultListener(permissionListener)
            Shizuku.removeBinderReceivedListener(binderListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
        } catch (_: Throwable) {
        }
    }
}

private fun checkShizukuStatus(context: Context): ShizukuStatus {
    val installed = try {
        context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
        true
    } catch (_: Exception) {
        false
    }
    if (!installed) return ShizukuStatus.NOT_INSTALLED

    return try {
        if (!Shizuku.pingBinder()) {
            ShizukuStatus.NOT_RUNNING
        } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            ShizukuStatus.READY
        } else {
            ShizukuStatus.PERMISSION_REQUIRED
        }
    } catch (_: Throwable) {
        ShizukuStatus.NOT_RUNNING
    }
}

private fun runShizukuCommand(cmd: String): Boolean {
    return try {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        method.isAccessible = true
        val process = method.invoke(
            null,
            arrayOf("sh", "-c", cmd),
            null,
            null
        ) as? ShizukuRemoteProcess ?: return false

        val exitCode = process.waitFor()
        process.destroy()
        exitCode == 0
    } catch (_: Throwable) {
        false
    }
}

private fun loadUserApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val selfPkg = context.packageName
    return try {
        pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { info ->
                info.packageName != selfPkg &&
                    info.packageName != SHIZUKU_PKG &&
                    (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 &&
                    pm.getLaunchIntentForPackage(info.packageName) != null
            }
            .map { info ->
                AppEntry(
                    label = pm.getApplicationLabel(info).toString(),
                    packageName = info.packageName
                )
            }
            .sortedBy { it.label.lowercase() }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun readSystemStats(context: Context): SystemStats {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    am.getMemoryInfo(memInfo)
    val totalMb = memInfo.totalMem / (1024L * 1024L)
    val availMb = memInfo.availMem / (1024L * 1024L)

    val statFs = StatFs(Environment.getDataDirectory().path)
    val totalGb = statFs.totalBytes / (1024f * 1024f * 1024f)
    val freeGb = statFs.availableBytes / (1024f * 1024f * 1024f)

    val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val percent = if (scale > 0) (level * 100) / scale else 0
    val tempRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
    val tempC = tempRaw / 10f

    return SystemStats(
        ramUsedMb = (totalMb - availMb).coerceAtLeast(0),
        ramTotalMb = totalMb.coerceAtLeast(1),
        storageFreeGb = freeGb,
        storageTotalGb = totalGb.coerceAtLeast(1f),
        batteryPercent = percent,
        tempCelsius = tempC
    )
}

private suspend fun measurePingMs(): Int? = withContext(Dispatchers.IO) {
    try {
        val start = System.currentTimeMillis()
        Socket().use { socket ->
            socket.connect(InetSocketAddress("1.1.1.1", 53), 1200)
        }
        (System.currentTimeMillis() - start).toInt()
    } catch (_: Exception) {
        null
    }
}

private fun openAppInfo(context: Context, packageName: String) {
    try {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "Could not open App Info", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun GameBoosterScreen(shizukuRefreshTrigger: Int) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var stats by remember { mutableStateOf(readSystemStats(context)) }
    var shizukuStatus by remember { mutableStateOf(checkShizukuStatus(context)) }
    var userApps by remember { mutableStateOf(loadUserApps(context)) }

    var savedGames by remember {
        mutableStateOf(prefs.getStringSet(KEY_GAMES, emptySet())?.toSet() ?: emptySet())
    }
    var stopApps by remember {
        mutableStateOf(prefs.getStringSet(KEY_STOP_APPS, emptySet())?.toSet() ?: emptySet())
    }

    var enableDnd by remember { mutableStateOf(prefs.getBoolean(KEY_ENABLE_DND, true)) }
    var enable90Hz by remember { mutableStateOf(prefs.getBoolean(KEY_ENABLE_90HZ, false)) }
    var enableGameMode by remember { mutableStateOf(prefs.getBoolean(KEY_ENABLE_GAME_MODE, true)) }
    var boostVolume by remember { mutableStateOf(prefs.getBoolean(KEY_BOOST_VOLUME, false)) }

    var showAddGameDialog by remember { mutableStateOf(false) }
    var showStopAppsDialog by remember { mutableStateOf(false) }
    var showThermalWarning by remember { mutableStateOf<String?>(null) }
    var noteDialogGame by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf("Ready to boost") }
    var isBoosting by remember { mutableStateOf(false) }

    LaunchedEffect(shizukuRefreshTrigger) {
        shizukuStatus = checkShizukuStatus(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            val base = readSystemStats(context)
            val ping = measurePingMs()
            stats = base.copy(pingMs = ping)
            shizukuStatus = checkShizukuStatus(context)
            delay(4000)
        }
    }

    fun launchWithBoost(gamePkg: String, bypassThermal: Boolean = false) {
        if (!bypassThermal && stats.tempCelsius >= 39f) {
            showThermalWarning = gamePkg
            return
        }

        scope.launch {
            isBoosting = true
            statusMessage = "Optimizing device..."

            if (enableDnd) {
                try {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (nm.isNotificationPolicyAccessGranted) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    }
                } catch (_: Exception) {
                }
            }

            if (boostVolume) {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, (maxVol * 0.85f).toInt(), 0)
                } catch (_: Exception) {
                }
            }

            var stoppedCount = 0
            val currentShizuku = checkShizukuStatus(context)
            if (currentShizuku == ShizukuStatus.READY) {
                withContext(Dispatchers.IO) {
                    val targets = stopApps.filter { it != gamePkg && it != context.packageName }
                    for (pkg in targets) {
                        if (runShizukuCommand("am force-stop $pkg")) {
                            stoppedCount++
                        }
                    }
                    if (enableGameMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runShizukuCommand("cmd game mode performance $gamePkg")
                    }
                    if (enable90Hz) {
                        runShizukuCommand("settings put system peak_refresh_rate 90")
                        runShizukuCommand("settings put system min_refresh_rate 90")
                    }
                }
                statusMessage = "Stopped $stoppedCount apps & applied boost!"
                Toast.makeText(
                    context,
                    "Boosted! Stopped $stoppedCount background apps.",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                try {
                    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                    stopApps.forEach { pkg ->
                        if (pkg != gamePkg) am.killBackgroundProcesses(pkg)
                    }
                } catch (_: Exception) {
                }
                statusMessage = "Launched (Enable Shizuku for real Force-Stop)"
                Toast.makeText(
                    context,
                    "Launched! Start Shizuku for real Force-Stop.",
                    Toast.LENGTH_SHORT
                ).show()
            }

            isBoosting = false
            val launchIntent = context.packageManager.getLaunchIntentForPackage(gamePkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } else {
                Toast.makeText(context, "Game not found on device", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFF1A237E), Color(0xFF004D61))))
                    .padding(18.dp)
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Text(
                                "MyGameBooster Pro",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                "Realme Note 70 • Smooth 60 FPS Ready",
                                fontSize = 12.sp,
                                color = Color(0xFFB3E5FC)
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = null,
                            tint = AccentCyan,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        statusMessage,
                        fontSize = 12.sp,
                        color = GoodGreen,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        item {
            val ramRatio = (stats.ramUsedMb.toFloat() / stats.ramTotalMb.toFloat()).coerceIn(0f, 1f)
            val tempColor = when {
                stats.tempCelsius < 36f -> GoodGreen
                stats.tempCelsius < 39f -> WarmAmber
                else -> HotRed
            }
            val tempLabel = when {
                stats.tempCelsius < 36f -> "Cool"
                stats.tempCelsius < 39f -> "Warm"
                else -> "Hot"
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Live Hardware Monitor", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "RAM: ${stats.ramUsedMb} / ${stats.ramTotalMb} MB",
                            fontSize = 13.sp,
                            color = TextMuted
                        )
                        Text(
                            "${(ramRatio * 100).toInt()}%",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = AccentCyan
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { ramRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        color = if (ramRatio > 0.85f) HotRed else AccentCyan,
                        trackColor = Color(0xFF263047)
                    )

                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatBadge(
                            title = "Temp",
                            value = String.format("%.1f°C (%s)", stats.tempCelsius, tempLabel),
                            color = tempColor
                        )
                        StatBadge(
                            title = "Battery",
                            value = "${stats.batteryPercent}%",
                            color = if (stats.batteryPercent > 25) GoodGreen else WarmAmber
                        )
                        StatBadge(
                            title = "Ping",
                            value = stats.pingMs?.let { "${it} ms" } ?: "—",
                            color = when {
                                stats.pingMs == null -> TextMuted
                                stats.pingMs!! < 80 -> GoodGreen
                                stats.pingMs!! < 140 -> WarmAmber
                                else -> HotRed
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        String.format(
                            "Free Storage: %.1f GB / %.1f
