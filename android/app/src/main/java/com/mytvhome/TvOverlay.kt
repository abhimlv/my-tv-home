package com.mytvhome

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A small card shown on top of whatever is playing (sleep-timer warning, a message from a paired phone).
 * Uses the accessibility overlay window type, so no "draw over other apps" permission is needed. It never
 * takes focus or touches; the service decides which remote keys dismiss it.
 */
class TvOverlay(private val svc: AccessibilityService) {
    enum class Kind { None, Sleep, Message }

    private val main = Handler(Looper.getMainLooper())
    private val wm by lazy { svc.getSystemService(WindowManager::class.java) }
    private var root: LinearLayout? = null
    private var title: TextView? = null
    private var body: TextView? = null
    @Volatile var kind = Kind.None; private set
    private val autoHide = Runnable { hide() }

    private fun dp(v: Float) = (v * svc.resources.displayMetrics.density).toInt()

    fun show(k: Kind, titleText: String, bodyText: String, timeoutMs: Long = 0) { main.post {
        ensureView()
        kind = k
        title!!.text = titleText
        body!!.text = bodyText
        body!!.visibility = if (bodyText.isEmpty()) View.GONE else View.VISIBLE
        root!!.background = card(if (k == Kind.Sleep) 0xF0302318.toInt() else 0xF0182230.toInt())
        main.removeCallbacks(autoHide)
        if (timeoutMs > 0) main.postDelayed(autoHide, timeoutMs)
    } }

    fun hide() { main.post {
        main.removeCallbacks(autoHide)
        kind = Kind.None
        root?.let { runCatching { wm.removeView(it) } }
        root = null; title = null; body = null
    } }

    private fun card(color: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(18f).toFloat(); setStroke(dp(1f), 0x55FFFFFF)
    }

    private fun ensureView() {
        if (root != null) return
        val t = TextView(svc).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 22f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val b = TextView(svc).apply {
            setTextColor(0xDDFFFFFF.toInt()); textSize = 17f; maxLines = 4
            setPadding(0, dp(6f), 0, 0)
        }
        val r = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26f), dp(18f), dp(26f), dp(18f))
            addView(t); addView(b)
        }
        val lp = WindowManager.LayoutParams(
            dp(560f), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(36f) }
        runCatching { wm.addView(r, lp) }.onFailure { return }
        root = r; title = t; body = b
    }
}

/**
 * Puts the TV in standby after N minutes. Lives in the always-running `:homekey` process. One minute
 * before, a card warns; any remote button cancels. Turning the TV off by hand also cancels it.
 */
class SleepTimer(private val svc: HomeKeyService, private val overlay: TvOverlay) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var at = 0L; private set          // wall-clock ms, 0 = off

    private val tick = object : Runnable {
        override fun run() {
            if (at == 0L) return
            val left = at - System.currentTimeMillis()
            when {
                left <= 0 -> { overlay.hide(); clear(); svc.goToSleep() }
                left <= WARN_MS -> {
                    overlay.show(TvOverlay.Kind.Sleep, "Going to standby in ${(left + 999) / 1000} s",
                        "Sleep timer · press any button to keep watching")
                    main.postDelayed(this, 1000)
                }
                else -> main.postDelayed(this, minOf(left - WARN_MS, 30_000L))
            }
        }
    }

    fun restore() {
        val saved = Store.sleepAt(svc)
        if (saved > System.currentTimeMillis()) { at = saved; main.post(tick) } else if (saved != 0L) clear()
    }

    fun set(minutes: Int) {
        if (minutes <= 0) { clear(); return }
        at = System.currentTimeMillis() + minutes.coerceAtMost(240) * 60_000L
        Store.write(svc, "sleep_at", at.toString())
        if (overlay.kind == TvOverlay.Kind.Sleep) overlay.hide()
        main.removeCallbacks(tick); main.post(tick)
        Store.send(svc, Store.ACTION_CHANGED)
    }

    val warning get() = at != 0L && overlay.kind == TvOverlay.Kind.Sleep

    fun cancelByUser() {
        clear()
        overlay.show(TvOverlay.Kind.Message, "Sleep timer cancelled", "", 2500)
    }

    fun clear() {
        val was = at != 0L
        at = 0L
        main.removeCallbacks(tick)
        Store.delete(svc, "sleep_at")
        if (overlay.kind == TvOverlay.Kind.Sleep) overlay.hide()
        if (was) Store.send(svc, Store.ACTION_CHANGED)
    }

    companion object { private const val WARN_MS = 60_000L }
}
