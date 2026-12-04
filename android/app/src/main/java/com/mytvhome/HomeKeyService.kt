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

/**
 * Home-button redirect for firmware where the stock launcher cannot be replaced as default HOME.
 *
 * What it does, and nothing else:
 *  - Short press of the remote's Home key  -> open TV Home.
 *  - Long press (hold ~0.8 s) of Home      -> open the stock Google TV home (escape hatch).
 *  - Right after a full restart or waking from standby, if the stock Google TV home is what comes
 *    to the front, switch to TV Home instead. (On standby the stock launcher deliberately starts
 *    itself, so without this the TV always wakes onto Google TV home.) If the TV wakes onto an
 *    HDMI input, live TV or any other app, it is left alone.
 * It never reads screen content (canRetrieveWindowContent=false): it only sees the Home key and the
 * package name of the app whose window comes to the front. Every other key passes straight through.
 * Disable it any time in Settings > Device Preferences > Accessibility.
 */
class HomeKeyService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var tvHomeRequestedAt = 0L
    private var downAt = 0L
    private var longFired = false
    /** Armed when the screen turns off (or at boot): the next stock-home appearance after waking is replaced. */
    private var armed = false
    /** Once awake, stop watching after this uptime. 0 = no deadline yet (still asleep). */
    private var redirectUntil = 0L
    private val power by lazy { getSystemService(PowerManager::class.java) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { armed = true; redirectUntil = 0L }
                Intent.ACTION_SCREEN_ON -> if (armed) redirectUntil = SystemClock.uptimeMillis() + WAKE_WINDOW_MS
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "connected")
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        // After a cold boot the system shows its own HOME first; switch to ours once.
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            openTvHome("boot")
            armed = true                                            // stock home may still start late
            redirectUntil = SystemClock.uptimeMillis() + 60_000L
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    /**
     * Must return fast: Android waits only ~500 ms for an accessibility service to claim a key, then delivers
     * it to the system anyway (which opens the stock home). So decide here, and do the slow startActivity
     * on the next main-loop turn.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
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

    companion object {
        private const val TAG = "TvHomeKey"
        private const val LONG_PRESS_MS = 800L
        private const val BOOT_WINDOW_MS = 3 * 60_000L
        private const val WAKE_WINDOW_MS = 10_000L
        private const val RECOVER_WINDOW_MS = 2_000L
        const val STOCK_PKG = "com.google.android.tvlauncher"
    }
}
