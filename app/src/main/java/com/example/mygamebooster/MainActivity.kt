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
private val GoodGreen = Color(0xFF00E676)
private val WarmAmber = Color(0xFFFFC107)
private val HotRed = Color(0xFFFF5252)
private val TextPrimary = Color(0xFFF3F6FC)
private val TextMuted = Color(0xFF9AA5B8)

private const val PREFS_NAME = "my_game_booster_prefs"
private const val KEY_GAMES = "saved_games"
private const val KEY_STOP_APPS = "apps_to_force_stop"
private const val KEY_DND = "enable_dnd"
private const val KEY_90HZ = "enable_90hz"
private const val KEY_GAMEMODE = "enable_game_mode"
private const val KEY_VOL = "boost_volume"
private const val KEY_NOTE = "note_"
private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

data class AppEntry(val label: String, val packageName: String)
enum class ShizukuStatus { NOT_INSTALLED, NOT_RUNNING, PERMISSION_REQUIRED, READY }
data class SystemStats(
    val ramUsedMb: Long = 0,
    val ramTotalMb: Long = 1,
    val freeGb: Int = 0,
    val totalGb: Int = 1,
    val battery: Int = 0,
    val tempC: Float = 0f,
    val pingMs: Int? = null
)

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    private val permListener = Shizuku.OnRequestPermissionResultListener { _, res ->
        tick++
        if (res == PackageManager.PERMISSION_GRANTED) Toast.makeText(this, "Shizuku Ready!", Toast.LENGTH_SHORT).show()
    }
    private val binderListener = Shizuku.OnBinderReceivedListener { tick++ }
    private val deadListener = Shizuku.OnBinderDeadListener { tick++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            Shizuku.addRequestPermissionResultListener(permListener)
            Shizuku.addBinderReceivedListener(binderListener)
            Shizuku.addBinderDeadListener(deadListener)
        } catch (_: Throwable) {}

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = AccentCyan, background = BgDark, surface = CardDark, onBackground = TextPrimary, onSurface = TextPrimary)) {
                Surface(modifier = Modifier.fillMaxSize(), color = BgDark) {
                    GameBoosterScreen(tick)
                }
            }
        }
    }

    override fun onResume() { super.onResume(); tick++ }
    override fun onDestroy() {
        super.onDestroy()
        try {
            Shizuku.removeRequestPermissionResultListener(permListener)
            Shizuku.removeBinderReceivedListener(binderListener)
            Shizuku.removeBinderDeadListener(deadListener)
        } catch (_: Throwable) {}
    }
}

private fun checkShizuku(ctx: Context): ShizukuStatus {
    val ok = try { ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true } catch (_: Exception) { false }
    if (!ok) return ShizukuStatus.NOT_INSTALLED
    return try {
        when {
            !Shizuku.pingBinder() -> ShizukuStatus.NOT_RUNNING
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuStatus.READY
            else -> ShizukuStatus.PERMISSION_REQUIRED
        }
    } catch (_: Throwable) { ShizukuStatus.NOT_RUNNING }
}

private fun runShizuku(cmd: String): Boolean = try {
    val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
    m.isAccessible = true
    val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as? ShizukuRemoteProcess ?: return false
    val code = p.waitFor()
    p.destroy()
    code == 0
} catch (_: Throwable) { false }

private fun loadApps(ctx: Context): List<AppEntry> = try {
    val pm = ctx.packageManager
    pm.getInstalledApplications(PackageManager.GET_META_DATA)
        .filter { it.packageName != ctx.packageName && it.packageName != SHIZUKU_PKG && (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && pm.getLaunchIntentForPackage(it.packageName) != null }
        .map { AppEntry(pm.getApplicationLabel(it).toString(), it.packageName) }
        .sortedBy { it.label.lowercase() }
} catch (_: Exception) { emptyList() }

private fun readStats(ctx: Context): SystemStats {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    val sf = StatFs(Environment.getDataDirectory().path)
    val bi = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val lvl = bi?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val sc = bi?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val t = (bi?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
    return SystemStats(
        ramUsedMb = ((mi.totalMem - mi.availMem) / 1048576L).coerceAtLeast(0),
        ramTotalMb = (mi.totalMem / 1048576L).coerceAtLeast(1),
        freeGb = (sf.availableBytes / 1073741824L).toInt(),
        totalGb = (sf.totalBytes / 1073741824L).toInt().coerceAtLeast(1),
        battery = if (sc > 0) (lvl * 100) / sc else 0,
        tempC = t
    )
}

private suspend fun pingMs(): Int? = withContext(Dispatchers.IO) {
    try {
        val s = System.currentTimeMillis()
        Socket().use { it.connect(InetSocketAddress("1.1.1.1", 53), 1200) }
        (System.currentTimeMillis() - s).toInt()
    } catch (_: Exception) { null }
}

private fun openInfo(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", pkg, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    } catch (_: Exception) {}
}

@Composable
private fun StatBadge(title: String, value: String, color: Color) {
    Column {
        Text(title, fontSize = 11.sp, color = TextMuted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(5.dp))
            Text(value, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun GameBoosterScreen(refreshTick: Int) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var stats by remember { mutableStateOf(readStats(ctx)) }
    var shizuku by remember { mutableStateOf(checkShizuku(ctx)) }
    var apps by remember { mutableStateOf(loadApps(ctx)) }
    var games by remember { mutableStateOf(prefs.getStringSet(KEY_GAMES, emptySet())?.toSet() ?: emptySet()) }
    var stopList by remember { mutableStateOf(prefs.getStringSet(KEY_STOP_APPS, emptySet())?.toSet() ?: emptySet()) }

    var dnd by remember { mutableStateOf(prefs.getBoolean(KEY_DND, true)) }
    var hz90 by remember { mutableStateOf(prefs.getBoolean(KEY_90HZ, false)) }
    var gm by remember { mutableStateOf(prefs.getBoolean(KEY_GAMEMODE, true)) }
    var vol by remember { mutableStateOf(prefs.getBoolean(KEY_VOL, false)) }

    var showAdd by remember { mutableStateOf(false) }
    var showStop by remember { mutableStateOf(false) }
    var hotGame by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Ready to boost") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(refreshTick) { shizuku = checkShizuku(ctx) }
    LaunchedEffect(Unit) {
        while (true) {
            stats = readStats(ctx).copy(pingMs = pingMs())
            shizuku = checkShizuku(ctx)
            delay(4000)
        }
    }

    fun launch(pkg: String, force: Boolean = false) {
        if (!force && stats.tempC >= 39f) { hotGame = pkg; return }
        scope.launch {
            busy = true
            status = "Boosting..."
            if (dnd) {
                try {
                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                } catch (_: Exception) {}
            }
            if (vol) {
                try {
                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, (am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * 0.85f).toInt(), 0)
                } catch (_: Exception) {}
            }
            var stopped = 0
            if (checkShizuku(ctx) == ShizukuStatus.READY) {
                withContext(Dispatchers.IO) {
                    stopList.filter { it != pkg }.forEach { if (runShizuku("am force-stop $it")) stopped++ }
                    if (gm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runShizuku("cmd game mode performance $pkg")
                    if (hz90) {
                        runShizuku("settings put system peak_refresh_rate 90")
                        runShizuku("settings put system min_refresh_rate 90")
                    }
                }
                status = "Stopped $stopped apps & boosted!"
                Toast.makeText(ctx, "Stopped $stopped apps!", Toast.LENGTH_SHORT).show()
            } else {
                try {
                    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                    stopList.filter { it != pkg }.forEach { am.killBackgroundProcesses(it) }
                } catch (_: Exception) {}
                status = "Launched (Start Shizuku for Force-Stop)"
            }
            busy = false
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ctx.startActivity(it) }
        }
    }

    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp)) {
        item {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Brush.horizontalGradient(listOf(Color(0xFF1A237E), Color(0xFF004D61)))).padding(16.dp)) {
                Column {
                    Text("MyGameBooster Pro", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("Realme Note 70 • Smooth 60 FPS", fontSize = 12.sp, color = Color(0xFFB3E5FC))
                    Spacer(Modifier.height(6.dp))
                    Text(status, fontSize = 12.sp, color = GoodGreen)
                }
            }
        }

        item {
            val ratio = (stats.ramUsedMb.toFloat() / stats.ramTotalMb.toFloat()).coerceIn(0f, 1f)
            val tColor = if (stats.tempC < 36f) GoodGreen else if (stats.tempC < 39f) WarmAmber else HotRed
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("RAM: ${stats.ramUsedMb} / ${stats.ramTotalMb} MB", fontSize = 13.sp, color = TextMuted)
                        Text("${(ratio * 100).toInt()}%", fontSize = 13.sp, color = AccentCyan, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(6.dp)), color = if (ratio > 0.85f) HotRed else AccentCyan, trackColor = Color(0xFF263047))
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        StatBadge("Temp", "${stats.tempC}°C", tColor)
                        StatBadge("Battery", "${stats.battery}%", if (stats.battery > 25) GoodGreen else WarmAmber)
                        StatBadge("Ping", stats.pingMs?.let { "$it ms" } ?: "--", if ((stats.pingMs ?: 999) < 100) GoodGreen else WarmAmber)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Free Storage: ${stats.freeGb} / ${stats.totalGb} GB", fontSize = 12.sp, color = TextMuted)
                }
            }
        }

        item {
            val sLabel = when (shizuku) {
                ShizukuStatus.READY -> "Shizuku Ready"
                ShizukuStatus.PERMISSION_REQUIRED -> "Allow Needed"
                ShizukuStatus.NOT_RUNNING -> "Not Running"
                ShizukuStatus.NOT_INSTALLED -> "Not Installed"
            }
            val sColor = if (shizuku == ShizukuStatus.READY) GoodGreen else if (shizuku == ShizukuStatus.NOT_INSTALLED) HotRed else WarmAmber
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Shizuku Engine", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(sLabel, color = sColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shizuku == ShizukuStatus.PERMISSION_REQUIRED) {
                            Button(onClick = { try { Shizuku.requestPermission(1001) } catch (_: Throwable) {} }, colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)) {
                                Text("Allow", color = BgDark, fontWeight = FontWeight.Bold)
                            }
                        } else if (shizuku == ShizukuStatus.NOT_RUNNING) {
                            Button(onClick = { ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)?.let { ctx.startActivity(it) } }, colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)) {
                                Text("Open Shizuku", color = BgDark, fontWeight = FontWeight.Bold)
                            }
                        }
                        OutlinedButton(onClick = { showStop = true }) { Text("Stop List (${stopList.size})") }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Boost Settings", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    ToggleRow("Do Not Disturb", dnd) {
                        dnd = it; prefs.edit().putBoolean(KEY_DND, it).apply()
                        if (it) {
                            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            if (!nm.isNotificationPolicyAccessGranted) ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        }
                    }
                    ToggleRow("Android 15 Game Mode (Shizuku)", gm) { gm = it; prefs.edit().putBoolean(KEY_GAMEMODE, it).apply() }
                    ToggleRow("Force 90Hz Refresh Rate (Shizuku)", hz90) { hz90 = it; prefs.edit().putBoolean(KEY_90HZ, it).apply() }
                    ToggleRow("Boost Volume (85%)", vol) { vol = it; prefs.edit().putBoolean(KEY_VOL, it).apply() }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                val ok = checkShizuku(ctx) == ShizukuStatus.READY && runShizuku("settings delete system peak_refresh_rate && settings delete system min_refresh_rate")
                                withContext(Dispatchers.Main) { Toast.makeText(ctx, if (ok) "Hz Restored" else "Start Shizuku first", Toast.LENGTH_SHORT).show() }
                            }
                        }, modifier = Modifier.weight(1f)) { Text("Restore Hz", fontSize = 12.sp) }
                        OutlinedButton(onClick = { try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (_: Exception) {} }, modifier = Modifier.weight(1f)) { Text("Dev Options", fontSize = 12.sp) }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2236)), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Realme Note 70 Anti-Lag Preset", fontWeight = FontWeight.Bold, color = WarmAmber, fontSize = 14.sp)
                    Text("Smooth/Low Graphics • Shadows Off • Stable 60 FPS • Turn OFF Dynamic RAM Expansion", fontSize = 12.sp, color = TextPrimary)
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("My Games (${games.size})", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Button(onClick = { apps = loadApps(ctx); showAdd = true }, colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)) {
                    Text("+ Add Game", color = BgDark, fontWeight = FontWeight.Bold)
                }
            }
        }

        items(games.toList().sorted()) { pkg ->
            val label = apps.find { it.packageName == pkg }?.label ?: pkg
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { val u = games - pkg; games = u; prefs.edit().putStringSet(KEY_GAMES, u).apply() }) {
                            Icon(Icons.Default.Delete, "Remove", tint = HotRed)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { launch(pkg) }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = GoodGreen), modifier = Modifier.weight(1f)) {
                            Text("Boost & Launch", color = BgDark, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(onClick = { openInfo(ctx, pkg) }) { Text("App Info", fontSize = 12.sp) }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AlertDialog(onDismissRequest = { showAdd = false }, containerColor = CardDark, title = { Text("Select Game") }, text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(apps) { app ->
                    val on = games.contains(app.packageName)
                    Row(Modifier.fillMaxWidth().clickable {
                        val u = if (on) games - app.packageName else games + app.packageName
                        games = u; prefs.edit().putStringSet(KEY_GAMES, u).apply()
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = {
                            val u = if (it) games + app.packageName else games - app.packageName
                            games = u; prefs.edit().putStringSet(KEY_GAMES, u).apply()
                        })
                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showAdd = false }) { Text("Done", color = AccentCyan) } })
    }

    if (showStop) {
        AlertDialog(onDismissRequest = { showStop = false }, containerColor = CardDark, title = { Text("Apps to Force-Stop") }, text = {
            Column {
                Text("Do NOT select Phone, Messages, WhatsApp or Banking apps.", fontSize = 12.sp, color = WarmAmber)
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(apps) { app ->
                        val on = stopList.contains(app.packageName)
                        Row(Modifier.fillMaxWidth().clickable {
                            val u = if (on) stopList - app.packageName else stopList + app.packageName
                            stopList = u; prefs.edit().putStringSet(KEY_STOP_APPS, u).apply()
                        }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = on, onCheckedChange = {
                                val u = if (it) stopList + app.packageName else stopList - app.packageName
                                stopList = u; prefs.edit().putStringSet(KEY_STOP_APPS, u).apply()
                            })
                            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (shizuku != ShizukuStatus.READY && on) {
                                TextButton(onClick = { openInfo(ctx, app.packageName) }) { Text("Stop", color = WarmAmber, fontSize = 11.sp) }
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showStop = false }) { Text("Save", color = AccentCyan) } })
    }

    hotGame?.let { pkg ->
        AlertDialog(onDismissRequest = { hotGame = null }, containerColor = CardDark, title = { Text("Phone is Hot (${stats.tempC}°C)", color = HotRed) },
            text = { Text("Playing while hot causes lag. Cool down first?") },
            confirmButton = { TextButton(onClick = { hotGame = null; launch(pkg, true) }) { Text("Launch Anyway", color = WarmAmber) } },
            dismissButton = { TextButton(onClick = { hotGame = null }) { Text("Cool Down", color = GoodGreen) } }
        )
    }
}
