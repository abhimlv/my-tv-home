package com.mytvhome

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.mytvhome.phone.PhoneServer
import com.mytvhome.phone.TvControl

/**
 * TV Home's always-running helper (its own `:homekey` process, so the home screen being reclaimed for memory
 * never takes it down).
 *
 * Home button:
 *  - Short press of the remote's Home key  -> open TV Home.
 *  - Long press (hold ~0.8 s) of Home      -> open the stock Google TV home if it is enabled.
 *  - After a restart or waking from standby, if the stock Google TV home comes to the front, switch to TV Home.
 * Extras that need to work while another app is on screen:
 *  - Sleep timer (puts the TV in standby; 60 s warning card; any button cancels).
 *  - The family phone server (LAN only, paired phones) and its on-screen message cards.
 *
 * It never reads screen content (canRetrieveWindowContent=false): it only sees remote key presses and the
 * package name of the app whose window comes to the front. Keys pass straight through except Home, and a
 * key pressed to dismiss a TV Home card.
 */
class HomeKeyService : AccessibilityService(), TvControl {
    private val main = Handler(Looper.getMainLooper())
    private var tvHomeRequestedAt = 0L
    private var downAt = 0L
    private var longFired = false
    /** A key whose DOWN dismissed a card: swallow its UP too. */
    private var swallowUp = -1
    /** Armed when the screen turns off (or at boot): the next stock-home appearance after waking is replaced. */
    private var armed = false
    /** Once awake, stop watching after this uptime. 0 = no deadline yet (still asleep). */
    private var redirectUntil = 0L
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val overlay by lazy { TvOverlay(this) }
    private val sleep by lazy { SleepTimer(this, overlay) }
    private val server by lazy { PhoneServer(this, this) }
    private val shell by lazy { com.mytvhome.adb.ShellBridge(this) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { armed = true; redirectUntil = 0L; sleep.clear(); overlay.hide(); autoClean("standby") }
                Intent.ACTION_SCREEN_ON -> if (armed) redirectUntil = SystemClock.uptimeMillis() + WAKE_WINDOW_MS
                Intent.ACTION_DREAMING_STARTED -> autoClean("screensaver")
            }
        }
    }

    /** Requests from TV Home's UI process (same app only). */
    private val appReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Store.ACTION_SLEEP -> sleep.set(i.getIntExtra(Store.EXTRA_MINUTES, 0))
                Store.ACTION_CLEAN_NOW -> runClean(emptySet(), "now")
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "connected")
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_DREAMING_STARTED)
        })
        ContextCompat.registerReceiver(this, appReceiver, IntentFilter().apply { addAction(Store.ACTION_SLEEP); addAction(Store.ACTION_CLEAN_NOW) },
            ContextCompat.RECEIVER_NOT_EXPORTED)
        sleep.restore()
        server.start()
        // After a cold boot the system shows its own HOME first; switch to ours once.
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            openTvHome("boot")
            armed = true                                            // stock home may still start late
            redirectUntil = SystemClock.uptimeMillis() + 60_000L
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { unregisterReceiver(appReceiver) }
        server.stop()
        shell.stop()
        overlay.hide()
        super.onDestroy()
    }

    /**
     * Must return fast: Android waits only ~500 ms for an accessibility service to claim a key, then delivers
     * it to the system anyway. So decide here, and do slow work (startActivity) on the next main-loop turn.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!down && event.keyCode == swallowUp) { swallowUp = -1; return true }
        if (sleep.warning) {                                         // any button keeps the TV on
            if (down && event.repeatCount == 0) { swallowUp = event.keyCode; main.post { sleep.cancelByUser() } }
            return true
        }
        if (overlay.kind == TvOverlay.Kind.Message && down && event.keyCode in DISMISS_KEYS) {
            swallowUp = event.keyCode; overlay.hide(); return true
        }
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) { downAt = event.eventTime; longFired = false }
                else if (!longFired && event.eventTime - downAt >= LONG_PRESS_MS) {
                    longFired = true; main.post { openStockHome() }
                }
            }
            KeyEvent.ACTION_UP -> {
                if (!longFired) {
                    if (event.eventTime - downAt >= LONG_PRESS_MS) main.post { openStockHome() }
                    else {
                        tvHomeRequestedAt = SystemClock.uptimeMillis()
                        main.post { openTvHome("key") }
                    }
                }
            }
        }
        return true   // consume Home so the system does not also open the stock launcher
    }

    private fun openTvHome(reason: String) {
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .putExtra(MainActivity.EXTRA_FROM_HOME_KEY, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
            Log.i(TAG, "opened TV Home ($reason)")
        } catch (e: Exception) {
            Log.w(TAG, "TV Home failed to open; falling back to stock home", e)
            openStockHome()
        }
    }

    private fun stockEnabled(): Boolean =
        runCatching { packageManager.getApplicationInfo(STOCK_PKG, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled }.getOrDefault(false)

    private fun openStockHome() {
        tvHomeRequestedAt = 0L                                       // the user asked for stock home
        if (!stockEnabled()) { openTvHome("stock disabled"); return }
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setComponent(ComponentName(STOCK_PKG, "$STOCK_PKG.MainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            // Last resort: whatever the system's default HOME is.
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        event.packageName?.toString()?.let { trackForeground(it, event.className?.toString().orEmpty()) }
        if (event.packageName?.toString() != STOCK_PKG) return
        // Safety net: if the system still opened the stock home right after a short Home press
        // (e.g. the device was too busy to honour the key claim in time), switch back once.
        if (tvHomeRequestedAt != 0L && SystemClock.uptimeMillis() - tvHomeRequestedAt < RECOVER_WINDOW_MS) {
            tvHomeRequestedAt = 0L
            openTvHome("recover")
            return
        }
        if (!armed) return
        if (!power.isInteractive) return                          // ignore the launcher's own sleep-time start
        if (redirectUntil != 0L && SystemClock.uptimeMillis() > redirectUntil) { armed = false; return }
        armed = false
        openTvHome("wake")
    }
    override fun onInterrupt() {}

    // ---- Auto memory clean ----

    /** The app the user is in: a package name, [FG_TV_HOME], or null (unknown, e.g. just booted). */
    @Volatile private var foreground: String? = null
    @Volatile private var lastCleanAt = 0L

    /**
     * Remember which app is really in front. Overlays that sit on top of an app (screensavers, keyboard,
     * voice search, system dialogs, TV Home's own cards) do not count, so "the app before the screensaver"
     * stays correct.
     */
    private fun trackForeground(pkg: String, cls: String) {
        when {
            pkg == packageName -> if (cls.endsWith(".MainActivity")) foreground = FG_TV_HOME   // dream / photo / cards: ignore
            pkg in FG_IGNORE || pkg in dreamPackages() -> {}
            cls.contains("InputMethod") || pkg.contains("inputmethod") || pkg.contains("keyboard") -> {}
            else -> foreground = pkg
        }
    }

    private fun dreamPackages(): Set<String> = runCatching {
        android.provider.Settings.Secure.getString(contentResolver, "screensaver_components").orEmpty()
            .split(',').mapNotNull { ComponentName.unflattenFromString(it)?.packageName }.toSet()
    }.getOrDefault(emptySet())

    /**
     * On standby / screensaver: if the user was on TV Home, close every background app; if they were inside an
     * app, keep that one and close the rest. At most once every 3 minutes (standby often follows the screensaver).
     */
    private fun autoClean(why: String) {
        if (!MemoryCleaner.autoEnabled(this)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastCleanAt < 3 * 60_000L) return
        lastCleanAt = now
        val fg = foreground
        runClean(if (fg == null || fg == FG_TV_HOME) emptySet() else setOf(fg), why)
    }

    private fun runClean(keep: Set<String>, why: String) {
        Thread {
            val wl = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvhome:clean").apply { acquire(20_000) }
            try {
                val r = MemoryCleaner.clean(this, shell, keep)
                MemoryCleaner.saveLast(this, r, why)
                Log.i(TAG, "clean ($why): kept ${keep.ifEmpty { setOf("nothing") }}, freed ${r.freedMb} MB, ok=${r.ok}")
            } catch (e: Exception) { Log.w(TAG, "clean failed", e) }
            finally { if (wl.isHeld) wl.release(); Store.send(this, Store.ACTION_CHANGED) }
        }.start()
    }

    /** Standby, the same way the system's "lock screen" accessibility action does it. */
    fun goToSleep() {
        val ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        Log.i(TAG, "sleep timer: standby requested (accepted=$ok)")
    }

    // ---- TvControl (phone requests; called on server threads) ----
    override fun goHome() { main.post { openTvHome("phone") } }
    override fun back() { performGlobalAction(GLOBAL_ACTION_BACK) }
    override fun setSleep(minutes: Int) { main.post { sleep.set(minutes) } }
    override fun sleepAt(): Long = sleep.at
    override fun showMessage(from: String, text: String) {
        overlay.show(TvOverlay.Kind.Message, "Message from $from", text, 15_000)
    }
    override fun pressKey(code: Int) = shell.key(code)
    override fun showPhoto(id: String) {
        main.post {
            runCatching {
                startActivity(Intent(this, PhotoActivity::class.java).putExtra(PhotoActivity.EXTRA_ID, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }.onFailure { Log.w(TAG, "cannot show photo", it) }
        }
    }

    companion object {
        private const val TAG = "TvHomeKey"
        private const val LONG_PRESS_MS = 800L
        private const val BOOT_WINDOW_MS = 3 * 60_000L
        private const val WAKE_WINDOW_MS = 10_000L
        private const val RECOVER_WINDOW_MS = 2_000L
        private val DISMISS_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)
        const val STOCK_PKG = "com.google.android.tvlauncher"
        private const val FG_TV_HOME = "<tv-home>"
        private val FG_IGNORE = setOf("android", "com.android.systemui", "com.google.android.katniss",
            "com.google.android.backdrop", STOCK_PKG, "com.google.android.tv.remote.service")
    }
}
