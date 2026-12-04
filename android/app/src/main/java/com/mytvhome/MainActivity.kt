package com.mytvhome

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mytvhome.ui.HomeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

enum class Overlay { None, Backgrounds, AllApps, More, AppActions }

/** All UI state lives here; MainActivity is singleTask and handles config changes itself. */
class HomeState(val prefs: Prefs) {
    var apps by mutableStateOf<List<TvApp>>(emptyList())
    var order by mutableStateOf(prefs.order)
    var hidden by mutableStateOf(prefs.hidden)
    var bgList by mutableStateOf<List<Bg>>(emptyList())
    var bg by mutableStateOf<LoadedBg?>(null)
    var weather by mutableStateOf<WeatherNow?>(null)
    var weatherAt by mutableStateOf(prefs.weatherAt)
    var weatherFailing by mutableStateOf(false)
    var overlay by mutableStateOf(Overlay.None)
    var arranging by mutableStateOf(false)
    var actionApp by mutableStateOf<String?>(null)
    var grabbed by mutableStateOf<String?>(null)
    var homeTick by mutableIntStateOf(0)
    var transitions by mutableStateOf(prefs.transitions)
    var rotateDaily by mutableStateOf(prefs.rotateDaily)
    var homeKeyOn by mutableStateOf(false)
    var stockHomeEnabled by mutableStateOf(true)

    val ordered: List<TvApp> get() = Apps.ordered(apps, order)
    val visible: List<TvApp> get() = ordered.filter { it.pkg !in hidden }

    fun move(pkg: String, delta: Int) {
        val list = ordered.map { it.pkg }.toMutableList()
        val i = list.indexOf(pkg); val j = (i + delta).coerceIn(0, list.lastIndex)
        if (i < 0 || i == j) return
        list.removeAt(i); list.add(j, pkg)
        order = list; prefs.order = list
    }

    fun toggleHidden(pkg: String) {
        hidden = if (pkg in hidden) hidden - pkg else hidden + pkg
        prefs.hidden = hidden
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var state: HomeState
    private var appsDirty = true

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { appsDirty = true; if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) reloadApps() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val t0 = System.nanoTime()
        state = HomeState(Prefs(this))
        state.transitions = state.transitions && systemAnimationsOn()
        state.homeKeyOn = homeKeyServiceOn()
        state.weather = state.prefs.weatherJson?.let { runCatching { Weather.parse(CITIES[0].name, it) }.getOrNull() }

        ContextCompat.registerReceiver(this, pkgReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent {
            HomeScreen(
                state = state,
                isHomeTask = { launchedAsHome },
                onLaunch = { Apps.launch(this, it) },
                onPickBg = { setBackground(it) },
                onToggleTransitions = { state.transitions = !state.transitions; state.prefs.transitions = state.transitions },
                onToggleRotate = { state.rotateDaily = !state.rotateDaily; state.prefs.rotateDaily = state.rotateDaily },
                onOpenAccessibility = {
                    val tries = listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS))
                    tries.firstOrNull { it.resolveActivity(packageManager) != null }?.let { safeStart(it) }
                },
                onOpenSettings = { safeStart(Intent(Settings.ACTION_SETTINGS)) },
                onOpenStockHome = {
                    safeStart(Intent(Intent.ACTION_MAIN).setComponent(
                        ComponentName("com.google.android.tvlauncher", "com.google.android.tvlauncher.MainActivity")))
                },
            )
        }

        lifecycleScope.launch {
            state.bgList = withContext(Dispatchers.IO) { Backgrounds.list(this@MainActivity) }
            pickInitialBackground()
            Log.i(TAG, "first background ready in ${(System.nanoTime() - t0) / 1_000_000} ms")
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (System.currentTimeMillis() - state.weatherAt > 30 * 60_000) refreshWeather()
                    delay(5 * 60_000)
                }
            }
        }
        launchedAsHome = isHomeIntent(intent)
    }

    private fun isHomeIntent(i: Intent?) =
        i != null && (i.hasCategory(Intent.CATEGORY_HOME) || i.getBooleanExtra(EXTRA_FROM_HOME_KEY, false))

    private var launchedAsHome = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isHomeIntent(intent)) launchedAsHome = true
        // Home pressed (or launcher icon) while we are already on top: reset to a calm state.
        state.overlay = Overlay.None; state.arranging = false; state.grabbed = null
        state.homeTick++
    }

    override fun onResume() {
        super.onResume()
        if (appsDirty) reloadApps()
        state.homeKeyOn = homeKeyServiceOn()
        state.stockHomeEnabled = runCatching {
            packageManager.getApplicationInfo(HomeKeyService.STOCK_PKG, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled }.getOrDefault(false)
        if (state.rotateDaily && state.bgList.isNotEmpty()) {
            val pick = state.bgList[LocalDate.now().dayOfYear % state.bgList.size]
            if (pick.id != state.bg?.bg?.id) setBackground(pick)
        }
    }

    override fun onDestroy() { unregisterReceiver(pkgReceiver); super.onDestroy() }

    private fun reloadApps() {
        appsDirty = false
        lifecycleScope.launch {
            val t = System.nanoTime()
            state.apps = withContext(Dispatchers.IO) { Apps.discover(this@MainActivity) }
            Log.i(TAG, "discovered ${state.apps.size} apps in ${(System.nanoTime() - t) / 1_000_000} ms")
        }
    }

    private fun pickInitialBackground() {
        val list = state.bgList
        val bg = if (state.rotateDaily) list[LocalDate.now().dayOfYear % list.size]
                 else list.firstOrNull { it.id == state.prefs.background } ?: list.first()
        setBackground(bg)
    }

    private fun setBackground(bg: Bg) {
        state.prefs.background = bg.id
        lifecycleScope.launch {
            state.bg = withContext(Dispatchers.IO) { Backgrounds.load(this@MainActivity, bg) }
        }
    }

    private suspend fun refreshWeather() {
        val city = CITIES[0]
        try {
            val raw = withContext(Dispatchers.IO) { Weather.fetchRaw(city) }
            state.weather = Weather.parse(city.name, raw)
            state.weatherAt = System.currentTimeMillis()
            state.prefs.weatherJson = raw; state.prefs.weatherAt = state.weatherAt
            state.weatherFailing = false
        } catch (e: Exception) {
            Log.w(TAG, "weather refresh failed: ${e.message}")
            state.weatherFailing = true
        }
    }


    private fun systemAnimationsOn(): Boolean =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    private fun safeStart(i: Intent) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Log.w(TAG, "cannot start $i", e) }
    }

    private fun homeKeyServiceOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, HomeKeyService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    companion object {
        const val TAG = "TvHome"
        const val EXTRA_FROM_HOME_KEY = "com.mytvhome.FROM_HOME_KEY"
    }
}
