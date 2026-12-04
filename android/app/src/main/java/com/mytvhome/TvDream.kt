package com.mytvhome

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.View
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * TV Home's screensaver: a slow slideshow of the backgrounds (family photos included) with the clock,
 * date, weather and air quality, drifting a little every minute. Dimmed at bedtime. Plain views and at
 * most two decoded photos, so it costs little memory on a 1 GB TV.
 */
class TvDream : DreamService() {
    private var view: DreamView? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false            // any button wakes
        isFullscreen = true
        val prefs = Prefs(this)
        val night = prefs.bedtime && Prefs.isNight()
        isScreenBright = !night
        view = DreamView(this, prefs, night).also { setContentView(it) }
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); view?.start() }
    override fun onDreamingStopped() { view?.stop(); super.onDreamingStopped() }
    override fun onDetachedFromWindow() { view?.stop(); view?.release(); view = null; super.onDetachedFromWindow() }
}

private class DreamView(ctx: Context, private val prefs: Prefs, private val night: Boolean) : View(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val slides: List<Bg> = Backgrounds.list(ctx).let { all ->
        val current = all.firstOrNull { it.id == prefs.background }
        listOfNotNull(current) + all.filter { it != current }.shuffled()
    }
    private var index = 0
    private var cur: Pair<Bg, Bitmap>? = null
    private var prev: Bitmap? = null
    private var fade = 1f
    private var fader: ValueAnimator? = null
    private var drift = 0
    private var weatherLine = ""
    private var running = false

    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clockPaint = text("sans-serif-light", 0xFFFFFFFF.toInt())
    private val ampmPaint = text("sans-serif", 0xD9FFFFFF.toInt())
    private val datePaint = text("sans-serif", 0xEBFFFFFF.toInt())
    private val infoPaint = text("sans-serif", 0xD9FFFFFF.toInt())
    private val creditPaint = text("sans-serif", 0x99FFFFFF.toInt()).apply { textAlign = Paint.Align.RIGHT }
    private val scrim = Paint()

    private fun text(face: String, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; typeface = Typeface.create(face, Typeface.NORMAL)
        setShadowLayer(12f, 0f, 2f, 0x73000000)
    }
    /** Text sizes relative to the screen height, applied in onSizeChanged. */
    private val rel = mapOf(clockPaint to 0.17f, ampmPaint to 0.035f, datePaint to 0.042f, infoPaint to 0.033f, creditPaint to 0.02f)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        rel.forEach { (p, r) -> p.textSize = h * r }
        scrim.shader = LinearGradient(0f, h * 0.35f, 0f, h.toFloat(), 0x00000000, 0xA6000000.toInt(), Shader.TileMode.CLAMP)
    }

    private val minuteTick = object : Runnable {
        override fun run() {
            drift = (drift + 1) % 8
            updateWeatherLine()
            invalidate()
            main.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 50)
        }
    }
    private val slideTick = object : Runnable {
        override fun run() { next(); main.postDelayed(this, SLIDE_MS) }
    }
    private val weatherTick = object : Runnable {
        override fun run() {
            io.execute { runCatching { if (Weather.refreshIfStale(prefs)) main.post { updateWeatherLine(); invalidate() } } }
            main.postDelayed(this, 15 * 60_000L)
        }
    }

    fun start() {
        if (running) return
        running = true
        updateWeatherLine()
        if (cur == null) next()
        main.post(minuteTick)
        main.postDelayed(slideTick, SLIDE_MS)
        main.post(weatherTick)
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        fader?.cancel()
    }

    fun release() {
        io.shutdownNow()
        cur?.second?.recycle(); prev?.recycle()
        cur = null; prev = null
    }

    private fun next() {
        if (slides.isEmpty()) return
        val bg = slides[index++ % slides.size]
        io.execute {
            val bmp = runCatching { Backgrounds.decode(context, bg) }.getOrNull() ?: return@execute
            main.post {
                if (!running && cur != null) { bmp.recycle(); return@post }
                prev?.recycle()
                prev = cur?.second
                cur = bg to bmp
                fader?.cancel()
                fader = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = if (prev == null) 0 else 1500
                    addUpdateListener { fade = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        }
    }

    private fun updateWeatherLine() {
        val w = prefs.weatherJson?.let { runCatching { Weather.parse(CITIES[0].name, it) }.getOrNull() }
        val a = prefs.airJson?.let { runCatching { Weather.parseAir(it) }.getOrNull() }
        weatherLine = listOfNotNull(
            w?.let { "${it.city}  ${it.temp.toInt()}°  ${Weather.label(it.code)}" },
            a?.let { "AQI ${it.aqi} ${it.category}" },
            w?.rain?.let { "Rain likely around ${it.at.format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h a"))}" },
        ).joinToString("   ·   ")
    }

    override fun onDraw(c: Canvas) {
        val w = width; val h = height
        c.drawColor(0xFF000000.toInt())
        val dst = Rect(0, 0, w, h)
        prev?.let { if (fade < 1f) { photoPaint.alpha = 255; c.drawBitmap(it, null, dst, photoPaint) } }
        cur?.second?.let { photoPaint.alpha = (fade * 255).toInt(); c.drawBitmap(it, null, dst, photoPaint) }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scrim)
        if (night) c.drawColor(0x8C000000.toInt())

        // Drift around the lower-left corner so nothing sits still for long.
        val dx = (drift % 4) * w * 0.012f
        val dy = (drift / 4) * h * 0.02f
        val left = w * 0.055f + dx
        val baseInfo = h * 0.89f - dy
        val now = LocalDateTime.now()
        val h24 = DateFormat.is24HourFormat(context)
        val time = now.format(DateTimeFormatter.ofPattern(if (h24) "HH:mm" else "h:mm"))
        val date = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()))
        if (weatherLine.isNotEmpty()) c.drawText(weatherLine, left, baseInfo, infoPaint)
        val baseDate = baseInfo - h * 0.065f
        c.drawText(date, left, baseDate, datePaint)
        val baseClock = baseDate - h * 0.06f
        c.drawText(time, left - h * 0.006f, baseClock, clockPaint)
        if (!h24) c.drawText(now.format(DateTimeFormatter.ofPattern("a", Locale.getDefault())).uppercase(),
            left + clockPaint.measureText(time) + h * 0.012f, baseClock - h * 0.012f, ampmPaint)
        cur?.first?.let { c.drawText(it.creditLine, w * 0.955f, h * 0.955f, creditPaint) }
    }

    companion object { private const val SLIDE_MS = 2 * 60_000L }
}
