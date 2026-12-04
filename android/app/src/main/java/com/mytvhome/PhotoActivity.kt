package com.mytvhome

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.concurrent.thread

/**
 * Full-screen photo sent from a phone ("Show on TV"). Plain views, own task: Back returns to whatever was
 * playing before. OK makes it the TV Home background.
 */
class PhotoActivity : Activity() {
    private var bg: Bg? = null
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xFF000000.toInt()) }
        hint = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val pad = (resources.displayMetrics.density * 14).toInt()
            setPadding(pad * 2, pad, pad * 2, pad)
            background = GradientDrawable().apply { setColor(0xB3000000.toInt()); cornerRadius = pad * 2f }
            text = "OK: use as TV Home background   ·   Back: close"
        }
        setContentView(FrameLayout(this).apply {
            addView(image, FrameLayout.LayoutParams(-1, -1))
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = (resources.displayMetrics.density * 28).toInt()
            })
        })
        load(intent.getStringExtra(EXTRA_ID), image)
        hint.postDelayed({ hint.animate().alpha(0f).setDuration(600).start() }, 6000)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        recreate()
    }

    private fun load(id: String?, into: ImageView) {
        thread {
            val b = Backgrounds.list(this).firstOrNull { it.id == id }
            val bmp = b?.let { runCatching { Backgrounds.decode(this, it) }.getOrNull() }
            runOnUiThread { if (bmp == null) finish() else { bg = b; into.setImageBitmap(bmp) } }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            bg?.let {
                val p = Prefs(this)
                p.background = it.id; p.rotateDaily = false
                hint.animate().cancel(); hint.alpha = 1f
                hint.text = "✓  Set as TV Home background"
                hint.postDelayed({ finish() }, 1200)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object { const val EXTRA_ID = "id" }
}
