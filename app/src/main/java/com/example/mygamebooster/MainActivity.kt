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
import androidx.compose.material.icons.filled.Delete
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

private const val PREFS = "my_game_booster_v4"
private const val K_GAMES = "saved_games"
private const val K_STOP = "stop_apps"
private const val K_DND = "dnd"
private const val K_90HZ = "hz90"
private const val K_GM = "game_mode"
private const val K_ANIM = "zero_anim"
private const val K_VOL = "boost_vol"
private const val K_SCALE = "downscale"
private const val K_SCALED = "is_wm_scaled"
private const val K_ORIG_W = "orig_w"
private const val K_ORIG_H = "orig_h"
private const val K_ORIG_D = "orig_d"
private const val K_LAST = "last_report"
private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

data class AppEntry(val label: String, val pkg: String)
enum class SzStatus { NOT_INSTALLED, NOT_RUNNING, NEED_PERM, READY }
data class SysStats(val ramUsed: Long = 0, val ramAvail: Long = 0, val ramTotal: Long = 1, val freeGb: Int = 0, val totalGb: Int = 1, val bat: Int = 0, val tempC: Float = 0f, val ping: Int? = null)

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    private val pList = Shizuku.OnRequestPermissionResultListener { _, r ->
        tick++
        if (r == PackageManager.PERMISSION_GRANTED) Toast.makeText(this, "Shizuku Ready!", Toast.LENGTH_SHORT).show()
    }
    private val bList = Shizuku.OnBinderReceivedListener { tick++ }
    private val dList = Shizuku.OnBinderDeadListener { tick++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            Shizuku.addRequestPermissionResultListener(pList)
            Shizuku.addBinderReceivedListener(bList)
            Shizuku.addBinderDeadListener(dList)
        } catch (_: Throwable) {}
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = AccentCyan, background = BgDark, surface = CardDark, onBackground = TextPrimary, onSurface = TextPrimary)) {
                Surface(Modifier.fillMaxSize(), color = BgDark) { BoosterV42Screen(tick) }
            }
        }
    }
    override fun onResume() { super.onResume(); tick++ }
    override fun onDestroy() {
        super.onDestroy()
        try {
            Shizuku.removeRequestPermissionResultListener(pList)
            Shizuku.removeBinderReceivedListener(bList)
            Shizuku.removeBinderDeadListener(dList)
        } catch (_: Throwable) {}
    }
}

private fun szCheck(ctx: Context): SzStatus {
    val inst = try { ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true } catch (_: Exception) { false }
    if (!inst) return SzStatus.NOT_INSTALLED
    return try {
        when {
            !Shizuku.pingBinder() -> SzStatus.NOT_RUNNING
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> SzStatus.READY
            else -> SzStatus.NEED_PERM
        }
    } catch (_: Throwable) { SzStatus.NOT_RUNNING }
}

private fun szRun(cmd: String): Boolean = try {
    val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
    m.isAccessible = true
    val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as? ShizukuRemoteProcess ?: return false
    val c = p.waitFor(); p.destroy(); c == 0
} catch (_: Throwable) { false }

private fun getApps(ctx: Context): List<AppEntry> = try {
    val pm = ctx.packageManager
    pm.getInstalledApplications(PackageManager.GET_META_DATA)
        .filter { it.packageName != ctx.packageName && it.packageName != SHIZUKU_PKG && (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && pm.getLaunchIntentForPackage(it.packageName) != null }
        .map { AppEntry(pm.getApplicationLabel(it).toString(), it.packageName) }
        .sortedBy { it.label.lowercase() }
} catch (_: Exception) { emptyList() }

private fun getStats(ctx: Context): SysStats {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
    val sf = StatFs(Environment.getDataDirectory().path)
    val bi = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val lvl = bi?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val sc = bi?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val t = (bi?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
    return SysStats(
        ramUsed = ((mi.totalMem - mi.availMem) / 1048576L).coerceAtLeast(0),
        ramAvail = (mi.availMem / 1048576L).coerceAtLeast(0),
        ramTotal = (mi.totalMem / 1048576L).coerceAtLeast(1),
        freeGb = (sf.availableBytes / 1073741824L).toInt(),
        totalGb = (sf.totalBytes / 1073741824L).toInt().coerceAtLeast(1),
        bat = if (sc > 0) (lvl * 100) / sc else 0,
        tempC = t
    )
}

private suspend fun getPing(): Int? = withContext(Dispatchers.IO) {
    try {
        val s = System.currentTimeMillis()
        Socket().use { it.connect(InetSocketAddress("1.1.1.1", 53), 1200) }
        (System.currentTimeMillis() - s).toInt()
    } catch (_: Exception) { null }
}

private fun openInfo(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", pkg, null); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    } catch (_: Exception) {}
}

@Composable
private fun StatPill(title: String, value: String, color: Color) {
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
private fun ToggleItem(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun BoosterV42Screen(refreshTick: Int) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var stats by remember { mutableStateOf(getStats(ctx)) }
    var sz by remember { mutableStateOf(szCheck(ctx)) }
    var apps by remember { mutableStateOf(getApps(ctx)) }
    var games by remember { mutableStateOf(prefs.getStringSet(K_GAMES, emptySet())?.toSet() ?: emptySet()) }
    var stopList by remember { mutableStateOf(prefs.getStringSet(K_STOP, emptySet())?.toSet() ?: emptySet()) }

    var dnd by remember { mutableStateOf(prefs.getBoolean(K_DND, true)) }
    var gm by remember { mutableStateOf(prefs.getBoolean(K_GM, true)) }
    var hz90 by remember { mutableStateOf(prefs.getBoolean(K_90HZ, false)) }
    var zeroAnim by remember { mutableStateOf(prefs.getBoolean(K_ANIM, true)) }
    var vol by remember { mutableStateOf(prefs.getBoolean(K_VOL, false)) }
    var downscale by remember { mutableStateOf(prefs.getString(K_SCALE, "0.85") ?: "0.85") }
    var lastReport by remember { mutableStateOf(prefs.getString(K_LAST, "Full-Screen Smooth Ready • RMX5313") ?: "") }

    var showAdd by remember { mutableStateOf(false) }
    var showStop by remember { mutableStateOf(false) }
    var hotGame by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(refreshTick) { sz = szCheck(ctx) }
    LaunchedEffect(Unit) {
        while (true) {
            stats = getStats(ctx).copy(ping = getPing())
            sz = szCheck(ctx)
            delay(4000)
        }
    }

    fun applyFullScreenScale(scaleStr: String) {
        val f = scaleStr.toFloatOrNull() ?: 1.0f
        if (f >= 0.99f) {
            szRun("wm size reset")
            szRun("wm density reset")
            prefs.edit().putBoolean(K_SCALED, false).apply()
            return
        }
        val dm = ctx.resources.displayMetrics
        if (!prefs.getBoolean(K_SCALED, false)) {
            prefs.edit()
                .putInt(K_ORIG_W, dm.widthPixels)
                .putInt(K_ORIG_H, dm.heightPixels)
                .putInt(K_ORIG_D, dm.densityDpi)
                .apply()
        }
        val ow = prefs.getInt(K_ORIG_W, dm.widthPixels).coerceAtLeast(360)
        val oh = prefs.getInt(K_ORIG_H, dm.heightPixels).coerceAtLeast(640)
        val od = prefs.getInt(K_ORIG_D, dm.densityDpi).coerceAtLeast(160)
        val baseW = minOf(ow, oh)
        val baseH = maxOf(ow, oh)
        val newW = (((baseW * f).toInt().coerceAtLeast(480)) / 2) * 2
        val newH = (((baseH * f).toInt().coerceAtLeast(1066)) / 2) * 2
        val newD = (od * f).toInt().coerceAtLeast(140)
        szRun("wm size ${newW}x${newH}")
        szRun("wm density $newD")
        prefs.edit().putBoolean(K_SCALED, true).apply()
    }

    fun launchBoost(pkg: String, bypass: Boolean = false) {
        if (!bypass && stats.tempC >= 39f) { hotGame = pkg; return }
        scope.launch {
            busy = true
            val beforeAvail = getStats(ctx).ramAvail
            lastReport = "Boosting & applying ${downscale}x full-screen..."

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
            if (szCheck(ctx) == SzStatus.READY) {
                withContext(Dispatchers.IO) {
                    szRun("cmd game reset $pkg")
                    stopList.filter { it != pkg }.forEach { if (szRun("am force-stop $it")) stopped++ }
                    szRun("pm trim-caches 1G")
                    if (gm) szRun("cmd game mode performance $pkg")
                    applyFullScreenScale(downscale)
                    if (zeroAnim) {
                        szRun("settings put global window_animation_scale 0")
                        szRun("settings put global transition_animation_scale 0")
                        szRun("settings put global animator_duration_scale 0")
                    }
                    if (hz90) {
                        szRun("settings put system peak_refresh_rate 90")
                        szRun("settings put system min_refresh_rate 90")
                    }
                }
                delay(450)
                val freed = (getStats(ctx).ramAvail - beforeAvail).coerceAtLeast(0)
                lastReport = "Stopped $stopped apps • +${freed} MB • Full ${downscale}x"
                prefs.edit().putString(K_LAST, lastReport).apply()
                Toast.makeText(ctx, lastReport, Toast.LENGTH_LONG).show()
            } else {
                try {
                    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                    stopList.filter { it != pkg }.forEach { am.killBackgroundProcesses(it) }
                } catch (_: Exception) {}
                lastReport = "Start Shizuku for Full-Screen Scale & Force-Stop"
            }

            busy = false
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ctx.startActivity(it) }
        }
    }

    fun restoreNormal() {
        scope.launch(Dispatchers.IO) {
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            } catch (_: Exception) {}
            val ok = szCheck(ctx) == SzStatus.READY
            if (ok) {
                szRun("wm size reset")
                szRun("wm density reset")
                prefs.edit().putBoolean(K_SCALED, false).apply()
                szRun("settings delete system peak_refresh_rate")
                szRun("settings delete system min_refresh_rate")
                szRun("settings put global window_animation_scale 0.5")
                szRun("settings put global transition_animation_scale 0.5")
                szRun("settings put global animator_duration_scale 0.5")
                games.forEach { szRun("cmd game reset $it") }
            }
            withContext(Dispatchers.Main) {
                lastReport = if (ok) "Restored native screen, Hz, DND & 0.5x Anim" else "DND off • Start Shizuku to restore screen"
                Toast.makeText(ctx, lastReport, Toast.LENGTH_SHORT).show()
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp)) {
        item {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Brush.horizontalGradient(listOf(Color(0xFF0D47A1), Color(0xFF006064)))).padding(16.dp)) {
                Column {
                    Text("MyGameBooster v4.2", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("Full-Screen Smooth • RMX5313 • T7250 • Android 16", fontSize = 11.sp, color = Color(0xFFB3E5FC))
                    Spacer(Modifier.height(6.dp))
                    Text(lastReport, fontSize = 12.sp, color = GoodGreen, fontWeight = FontWeight.Medium)
                }
            }
        }

        item {
            val ratio = (stats.ramUsed.toFloat() / stats.ramTotal.toFloat()).coerceIn(0f, 1f)
            val tCol = if (stats.tempC < 36f) GoodGreen else if (stats.tempC < 39f) WarmAmber else HotRed
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("RAM: ${stats.ramUsed} / ${stats.ramTotal} MB", fontSize = 13.sp, color = TextMuted)
                        Text("${(ratio * 100).toInt()}%", fontSize = 13.sp, color = AccentCyan, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(6.dp)), color = if (ratio > 0.85f) HotRed else AccentCyan, trackColor = Color(0xFF263047))
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        StatPill("Temp", "${stats.tempC}°C", tCol)
                        StatPill("Battery", "${stats.bat}%", if (stats.bat > 25) GoodGreen else WarmAmber)
                        StatPill("Ping", stats.ping?.let { "$it ms" } ?: "--", if ((stats.ping ?: 999) < 100) GoodGreen else WarmAmber)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Free Storage: ${stats.freeGb} / ${stats.totalGb} GB • Free RAM: ${stats.ramAvail} MB", fontSize = 12.sp, color = TextMuted)
                }
            }
        }

        item {
            val sTxt = when (sz) { SzStatus.READY -> "Shizuku Ready"; SzStatus.NEED_PERM -> "Allow Needed"; SzStatus.NOT_RUNNING -> "Not Running"; SzStatus.NOT_INSTALLED -> "Not Installed" }
            val sCol = if (sz == SzStatus.READY) GoodGreen else if (sz == SzStatus.NOT_INSTALLED) HotRed else WarmAmber
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Shizuku Power Engine", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(sTxt, color = sCol, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (sz == SzStatus.NEED_PERM) {
                            Button(onClick = { try { Shizuku.requestPermission(1001) } catch (_: Throwable) {} }, colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)) { Text("Allow", color = BgDark, fontWeight = FontWeight.Bold) }
                        } else if (sz == SzStatus.NOT_RUNNING) {
                            Button(onClick = { ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)?.let { ctx.startActivity(it) } }, colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)) { Text("Open Shizuku", color = BgDark, fontWeight = FontWeight.Bold) }
                        }
                        OutlinedButton(onClick = { showStop = true }) { Text("Stop List (${stopList.size})") }
                    }
                }
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Full-Screen Smooth Scale (No Black Bars)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("1.0" to "1.0x Normal", "0.85" to "0.85x Smooth", "0.75" to "0.75x Max").forEach { (v, lbl) ->
                            val sel = downscale == v
                            Button(
                                onClick = { downscale = v; prefs.edit().putString(K_SCALE, v).apply() },
                                colors = ButtonDefaults.buttonColors(containerColor = if (sel) AccentCyan else Color(0xFF263047)),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text(lbl, color = if (sel) BgDark else TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    ToggleItem("Do Not Disturb (Block Pop-ups)", dnd) {
                        dnd = it; prefs.edit().putBoolean(K_DND, it).apply()
                        if (it) {
                            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            if (!nm.isNotificationPolicyAccessGranted) ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        }
                    }
                    ToggleItem("Android 16 Game Mode (Performance)", gm) { gm = it; prefs.edit().putBoolean(K_GM, it).apply() }
                    ToggleItem("0x Animations While Gaming", zeroAnim) { zeroAnim = it; prefs.edit().putBoolean(K_ANIM, it).apply() }
                    ToggleItem("Force 90Hz Display (Shizuku)", hz90) { hz90 = it; prefs.edit().putBoolean(K_90HZ, it).apply() }
                    ToggleItem("Boost Volume (85%)", vol) { vol = it; prefs.edit().putBoolean(K_VOL, it).apply() }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { restoreNormal() }, colors = ButtonDefaults.buttonColors(containerColor = WarmAmber), modifier = Modifier.weight(1f)) {
                            Text("Restore Normal", color = BgDark, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (_: Exception) {} }, modifier = Modifier.weight(1f)) { Text("Dev Options", fontSize = 12.sp) }
                    }
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("My Games (${games.size})", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Button(onClick = { apps = getApps(ctx); showAdd = true }, colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)) { Text("+ Add Game", color = BgDark, fontWeight = FontWeight.Bold) }
            }
        }

        items(games.toList().sorted()) { pkg ->
            val label = apps.find { it.pkg == pkg }?.label ?: pkg
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { val u = games - pkg; games = u; prefs.edit().putStringSet(K_GAMES, u).apply() }) { Icon(Icons.Default.Delete, "Remove", tint = HotRed) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { launchBoost(pkg) }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = GoodGreen), modifier = Modifier.weight(1f)) {
                            Text("BOOST & LAUNCH", color = BgDark, fontWeight = FontWeight.Bold)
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
                    val on = games.contains(app.pkg)
                    Row(Modifier.fillMaxWidth().clickable {
                        val u = if (on) games - app.pkg else games + app.pkg
                        games = u; prefs.edit().putStringSet(K_GAMES, u).apply()
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = {
                            val u = if (it) games + app.pkg else games - app.pkg
                            games = u; prefs.edit().putStringSet(K_GAMES, u).apply()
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
                Text("Do NOT select Delta Force, Phone, Meezan Bank, or UBL Digital.", fontSize = 12.sp, color = WarmAmber)
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(apps) { app ->
                        val on = stopList.contains(app.pkg)
                        Row(Modifier.fillMaxWidth().clickable {
                            val u = if (on) stopList - app.pkg else stopList + app.pkg
                            stopList = u; prefs.edit().putStringSet(K_STOP, u).apply()
                        }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = on, onCheckedChange = {
                                val u = if (it) stopList + app.pkg else stopList - app.pkg
                                stopList = u; prefs.edit().putStringSet(K_STOP, u).apply()
                            })
                            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showStop = false }) { Text("Save", color = AccentCyan) } })
    }

    hotGame?.let { pkg ->
        AlertDialog(onDismissRequest = { hotGame = null }, containerColor = CardDark, title = { Text("Phone is Hot (${stats.tempC}°C)", color = HotRed) },
            text = { Text("Cool down for a few minutes to prevent lag.") },
            confirmButton = { TextButton(onClick = { hotGame = null; launchBoost(pkg, true) }) { Text("Launch Anyway", color = WarmAmber) } },
            dismissButton = { TextButton(onClick = { hotGame = null }) { Text("Cool Down", color = GoodGreen) } }
        )
    }
}
