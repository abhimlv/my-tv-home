package com.mytvhome

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.media.MediaMetadata
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mytvhome.phone.Pairing
import com.mytvhome.ui.HomeActions
import com.mytvhome.ui.HomeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

enum class Overlay { None, Backgrounds, AllApps, More, AppActions, Phone }

/** All UI state lives here; MainActivity is singleTask and handles config changes itself. */
class HomeState(val prefs: Prefs) {
    var apps by mutableStateOf<List<TvApp>>(emptyList())
    var order by mutableStateOf(prefs.order)
    var hidden by mutableStateOf(prefs.hidden)
    var bgList by mutableStateOf<List<Bg>>(emptyList())
    var bg by mutableStateOf<LoadedBg?>(null)
    var weather by mutableStateOf<WeatherNow?>(null)
    var air by mutableStateOf<AirNow?>(null)
    var weatherAt by mutableLongStateOf(prefs.weatherAt)
    var weatherFailing by mutableStateOf(false)
    var overlay by mutableStateOf(Overlay.None)
    var arranging by mutableStateOf(false)
    var actionApp by mutableStateOf<String?>(null)
    var grabbed by mutableStateOf<String?>(null)
    var homeTick by mutableIntStateOf(0)
    var transitions by mutableStateOf(prefs.transitions)
    var rotateDaily by mutableStateOf(prefs.rotateDaily)
    var bedtime by mutableStateOf(prefs.bedtime)
    var homeKeyOn by mutableStateOf(false)
    var stockHomeEnabled by mutableStateOf(true)
    var nowPlaying by mutableStateOf<NowPlaying?>(null)
    var mediaAccess by mutableStateOf(false)
    var sleepAt by mutableLongStateOf(0L)
    var sleepPreset by mutableIntStateOf(0)
    var phoneUrl by mutableStateOf<String?>(null)
    var phones by mutableStateOf<List<Pairing.Phone>>(emptyList())
    var memAvailable by mutableIntStateOf(0)
    var memLast by mutableStateOf<String?>(null)
    var memBusy by mutableStateOf(false)
    var autoClean by mutableStateOf(true)

    val ordered: List<TvApp> get() = Apps.ordered(apps, order, { it.pkg }, { it.label })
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

class MainActivity : ComponentActivity(), HomeActions {
    private lateinit var state: HomeState
    private var appsDirty = true
    private val handler = Handler(Looper.getMainLooper())

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { appsDirty = true; if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) reloadApps() }
    }
    /** The :homekey process changed shared state (phone sent a photo, sleep timer, pairing). */
    private val sharedReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { syncShared() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val t0 = System.nanoTime()
        state = HomeState(Prefs(this))
        state.transitions = state.transitions && systemAnimationsOn()
        state.homeKeyOn = homeKeyServiceOn()
        loadWeatherFromPrefs()

        ContextCompat.registerReceiver(this, pkgReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, sharedReceiver, IntentFilter(Store.ACTION_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent { HomeScreen(state = state, isHomeTask = { launchedAsHome }, actions = this) }

        lifecycleScope.launch {
            state.bgList = withContext(Dispatchers.IO) { Backgrounds.list(this@MainActivity) }
            pickInitialBackground()
            Log.i(TAG, "first background ready in ${(System.nanoTime() - t0) / 1_000_000} ms")
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) { refreshWeather(); delay(5 * 60_000) }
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
        if (state.overlay == Overlay.Phone) stopPairing()
        state.overlay = Overlay.None; state.arranging = false; state.grabbed = null
        state.homeTick++
    }

    override fun onStart() {
        super.onStart()
        startMedia()
        if (state.bg == null && state.bgList.isNotEmpty()) pickInitialBackground()   // released under memory pressure
    }

    /** In the background and Android is short of memory: give back the full-size photo (reloaded on return). */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            bgGeneration++                                         // cancel any load in flight
            state.bg = null
        }
    }

    override fun onResume() {
        super.onResume()
        if (appsDirty) reloadApps()
        state.homeKeyOn = homeKeyServiceOn()
        state.stockHomeEnabled = runCatching {
            packageManager.getApplicationInfo(HomeKeyService.STOCK_PKG, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled }.getOrDefault(false)
        state.rotateDaily = state.prefs.rotateDaily
        syncShared()
    }

    override fun onStop() {
        stopMedia()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(pkgReceiver); unregisterReceiver(sharedReceiver)
        super.onDestroy()
    }

    private fun reloadApps() {
        appsDirty = false
        lifecycleScope.launch {
            val t = System.nanoTime()
            state.apps = withContext(Dispatchers.IO) { Apps.discover(this@MainActivity) }
            Log.i(TAG, "discovered ${state.apps.size} dock items in ${(System.nanoTime() - t) / 1_000_000} ms")
        }
    }

    // ---- Backgrounds ----

    private fun pickInitialBackground() {
        val list = state.bgList
        if (list.isEmpty()) return
        val bg = if (state.rotateDaily) list[LocalDate.now().dayOfYear % list.size]
                 else list.firstOrNull { it.id == state.prefs.background } ?: list.first()
        setBackground(bg)
    }

    private var bgGeneration = 0

    /** Loads are async; only the most recent request may apply (an older, slower load must not win). */
    private fun setBackground(bg: Bg) {
        state.prefs.background = bg.id
        val gen = ++bgGeneration
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { Backgrounds.load(this@MainActivity, bg) }.getOrNull() }
            if (loaded != null && gen == bgGeneration) state.bg = loaded
        }
    }

    /** Re-read state the :homekey process may have changed. Cheap: a few small files. */
    private fun syncShared() {
        state.memBusy = false
        state.sleepAt = Store.sleepAt(this)
        if (state.sleepAt == 0L) state.sleepPreset = 0
        state.phones = Pairing.phones(this)
        refreshMemory()
        lifecycleScope.launch {
            val request = withContext(Dispatchers.IO) { Store.takeBgRequest(this@MainActivity) }
            val list = withContext(Dispatchers.IO) { Backgrounds.list(this@MainActivity) }
            state.bgList = list
            if (list.isEmpty()) return@launch
            val currentId = state.bg?.bg?.id
            when {
                request != null && list.any { it.id == request } -> {
                    state.rotateDaily = false; state.prefs.rotateDaily = false
                    setBackground(list.first { it.id == request })
                }
                state.rotateDaily -> {
                    val pick = list[LocalDate.now().dayOfYear % list.size]
                    if (pick.id != currentId) setBackground(pick)
                }
                state.prefs.background != currentId || list.none { it.id == currentId } ->
                    if (state.bg != null || currentId == null) pickInitialBackground()
            }
        }
    }

    // ---- Weather ----

    private fun loadWeatherFromPrefs() {
        state.weather = state.prefs.weatherJson?.let { runCatching { Weather.parse(CITIES[0].name, it) }.getOrNull() }
        state.air = state.prefs.airJson?.let { runCatching { Weather.parseAir(it) }.getOrNull() }
        state.weatherAt = state.prefs.weatherAt
    }

    private suspend fun refreshWeather() {
        try {
            withContext(Dispatchers.IO) { Weather.refreshIfStale(state.prefs) }
            state.weatherFailing = false
        } catch (e: Exception) {
            Log.w(TAG, "weather refresh failed: ${e.message}")
            state.weatherFailing = true
        }
        loadWeatherFromPrefs()                                     // also re-evaluates the rain alert window
    }

    // ---- Now playing (needs notification access; see MediaListener) ----

    private val msm by lazy { getSystemService(MediaSessionManager::class.java) }
    private var controllers: List<MediaController> = emptyList()
    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(s: PlaybackState?) = refreshNowPlaying()
        override fun onMetadataChanged(m: MediaMetadata?) = refreshNowPlaying()
        override fun onSessionDestroyed() = refreshNowPlaying()
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { bindControllers(it ?: emptyList()) }

    private fun startMedia() {
        state.mediaAccess = Media.accessGranted(this)
        if (!state.mediaAccess) { state.nowPlaying = null; return }
        runCatching {
            msm.addOnActiveSessionsChangedListener(sessionsListener, Media.listener(this), handler)
            bindControllers(msm.getActiveSessions(Media.listener(this)))
        }.onFailure { Log.w(TAG, "media sessions unavailable: ${it.message}") }
    }

    private fun stopMedia() {
        runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
        bindControllers(emptyList())
    }

    private fun bindControllers(list: List<MediaController>) {
        controllers.forEach { runCatching { it.unregisterCallback(controllerCallback) } }
        controllers = list
        list.forEach { it.registerCallback(controllerCallback, handler) }
        refreshNowPlaying()
    }

    private fun refreshNowPlaying() {
        state.nowPlaying = Media.pick(controllers)?.let { runCatching { Media.snapshot(it) }.getOrNull() }
    }

    private fun currentController() = Media.pick(controllers)

    // ---- HomeActions ----

    override fun launch(app: TvApp) = Apps.launch(this, app.target)
    override fun pickBg(bg: Bg) {
        if (state.rotateDaily) { state.rotateDaily = false; state.prefs.rotateDaily = false }
        setBackground(bg)
    }
    override fun toggleTransitions() { state.transitions = !state.transitions; state.prefs.transitions = state.transitions }
    override fun toggleRotate() { state.rotateDaily = !state.rotateDaily; state.prefs.rotateDaily = state.rotateDaily; if (state.rotateDaily) syncShared() }
    override fun toggleBedtime() { state.bedtime = !state.bedtime; state.prefs.bedtime = state.bedtime }

    override fun openAccessibility() {
        listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            .firstOrNull { it.resolveActivity(packageManager) != null }?.let { safeStart(it) }
    }
    override fun openSettings() = safeStart(Intent(Settings.ACTION_SETTINGS))
    override fun openStockHome() = safeStart(Intent(Intent.ACTION_MAIN).setComponent(
        ComponentName("com.google.android.tvlauncher", "com.google.android.tvlauncher.MainActivity")))
    override fun openGoogleTvSettings() = safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        android.net.Uri.fromParts("package", HomeKeyService.STOCK_PKG, null)))
    override fun openNotificationAccess() {
        listOf(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            .firstOrNull { it.resolveActivity(packageManager) != null }?.let { safeStart(it) }
    }

    override fun setSleep(minutes: Int) {
        val next = minutes
        state.sleepPreset = next
        state.sleepAt = if (next == 0) 0L else System.currentTimeMillis() + next * 60_000L     // optimistic
        Store.send(this, Store.ACTION_SLEEP) { putExtra(Store.EXTRA_MINUTES, next) }
    }

    override fun mediaPlayPause() { currentController()?.let(Media::playPause) }
    override fun mediaNext() { currentController()?.transportControls?.skipToNext() }
    override fun mediaOpen() { currentController()?.let { Media.open(this, it) } }

    override fun startPairing() {
        val ip = Pairing.localIp()
        state.phoneUrl = ip?.let { "http://$it:${Pairing.PORT}/#p=${Pairing.newCode(this)}" }
        state.phones = Pairing.phones(this)
    }
    override fun stopPairing() { Pairing.clearCode(this); state.phoneUrl = null }
    override fun forgetPhones() { Pairing.forgetAll(this); state.phones = emptyList(); startPairing() }
    override fun refreshPhones() { state.phones = Pairing.phones(this) }

    /** "freed 3 MB (now), 2:15 PM" — or why it could not run. */
    private fun refreshMemory() {
        state.autoClean = MemoryCleaner.autoEnabled(this)
        state.memLast = MemoryCleaner.last(this)?.let { l ->
            val t = java.time.Instant.ofEpochMilli(l.at).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern(if (android.text.format.DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a"))
            if (l.freedMb >= 0) "freed ${l.freedMb} MB (${l.why}), $t"
            else if (com.mytvhome.adb.ShellBridge.state(this) == "unavailable") "turn on Network debugging" else "allow debugging on the TV"
        }
        lifecycleScope.launch { state.memAvailable = withContext(Dispatchers.IO) { MemoryCleaner.availableMb(this@MainActivity) } }
    }

    /** Done by the Home-button service (it owns the debugging connection). From TV Home, every app is closed. */
    override fun freeMemory() {
        if (state.memBusy) return
        state.memBusy = true
        Store.send(this, Store.ACTION_CLEAN_NOW)
        lifecycleScope.launch { delay(90_000); state.memBusy = false }   // safety net if no reply
    }

    override fun toggleAutoClean() {
        state.autoClean = !state.autoClean
        MemoryCleaner.setAuto(this, state.autoClean)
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
