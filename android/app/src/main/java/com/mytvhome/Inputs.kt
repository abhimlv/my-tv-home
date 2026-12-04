package com.mytvhome

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.util.Log

/** Physical inputs (HDMI etc.) as reported by the TV's own input framework; names include any set in Settings. */
object Inputs {
    data class TvInput(val id: String, val label: String, val type: Int, val connected: Boolean)

    private val PHYSICAL = setOf(
        TvInputInfo.TYPE_HDMI, TvInputInfo.TYPE_COMPOSITE, TvInputInfo.TYPE_COMPONENT, TvInputInfo.TYPE_VGA,
        TvInputInfo.TYPE_SCART, TvInputInfo.TYPE_DVI, TvInputInfo.TYPE_SVIDEO, TvInputInfo.TYPE_DISPLAY_PORT,
    )

    fun list(ctx: Context): List<TvInput> {
        val tim = ctx.getSystemService(TvInputManager::class.java) ?: return emptyList()
        val all = runCatching { tim.tvInputList }.getOrElse { Log.w("TvHome", "inputs: ${it.message}"); emptyList() }
        val physical = all.filter { it.type in PHYSICAL && it.isPassthroughInput && !it.isHidden(ctx) }
        // An HDMI-CEC device appears as a child of its port with the device's own name: show it instead of the port.
        val withChildren = physical.mapNotNull { it.parentId }.toSet()
        var hdmiNo = 0
        return physical.filter { it.id !in withChildren }.mapNotNull { info ->
            val state = runCatching { tim.getInputState(info.id) }.getOrDefault(TvInputManager.INPUT_STATE_CONNECTED)
            val connected = state != TvInputManager.INPUT_STATE_DISCONNECTED
            if (info.type != TvInputInfo.TYPE_HDMI && !connected) return@mapNotNull null   // e.g. unused AV jack
            val label = (info.loadCustomLabel(ctx) ?: info.loadLabel(ctx))?.toString()?.takeIf { it.isNotBlank() }
                ?: if (info.type == TvInputInfo.TYPE_HDMI) "HDMI ${++hdmiNo}" else "AV"
            TvInput(info.id, label, info.type, connected)
        }.sortedBy { it.label }
    }

    fun launch(ctx: Context, id: String): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { Log.w("TvHome", "cannot switch to $id", e); false }

    /** A banner in the dock's style: dark gradient, a connector glyph and the input's name. */
    fun banner(label: String, type: Int, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFF3B4F6E.toInt(), 0xFF1A2231.toInt(), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = w * 0.017f; strokeJoin = Paint.Join.ROUND
        }
        val cx = w / 2f; val top = h * 0.2f
        if (type == TvInputInfo.TYPE_HDMI || type == TvInputInfo.TYPE_DVI || type == TvInputInfo.TYPE_DISPLAY_PORT) {
            // HDMI plug face: a wide trapezoid with an inner contact strip
            val pw = w * 0.30f; val ph = h * 0.2f; val inset = pw * 0.14f
            val p = Path().apply {
                moveTo(cx - pw / 2, top); lineTo(cx + pw / 2, top)
                lineTo(cx + pw / 2, top + ph * 0.45f); lineTo(cx + pw / 2 - inset, top + ph)
                lineTo(cx - pw / 2 + inset, top + ph); lineTo(cx - pw / 2, top + ph * 0.45f); close()
            }
            c.drawPath(p, stroke)
            c.drawRoundRect(RectF(cx - pw * 0.32f, top + ph * 0.3f, cx + pw * 0.32f, top + ph * 0.52f), 4f, 4f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() })
        } else {
            for ((i, col) in listOf(0xFFFFD54F, 0xFFFFFFFF, 0xFFE57373).withIndex()) {   // RCA jacks
                val x = cx + (i - 1) * w * 0.11f
                c.drawCircle(x, top + h * 0.1f, h * 0.075f, stroke.apply { color = col.toInt() })
            }
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); textSize = h * 0.17f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        var t = label
        while (text.measureText(t) > w * 0.9f && t.length > 3) t = t.dropLast(2) + "…"
        c.drawText(t, cx, h * 0.74f, text)
        text.apply { textSize = h * 0.1f; color = 0x99FFFFFF.toInt() }
        c.drawText("INPUT", cx, h * 0.89f, text)
        return b
    }
}
