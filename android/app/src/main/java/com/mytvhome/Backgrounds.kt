package com.mytvhome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONArray

data class Bg(val id: String, val name: String, val credit: String)

/** A loaded background: full image plus a tiny pre-blurred copy for the "frosted glass" panels. */
class LoadedBg(val bg: Bg, val image: ImageBitmap, val blurred: ImageBitmap)

object Backgrounds {
    fun list(ctx: Context): List<Bg> {
        val a = JSONArray(ctx.assets.open("bg/manifest.json").bufferedReader().use { it.readText() })
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Bg(o.getString("file").removeSuffix(".jpg"), o.getString("name"), o.getString("credit"))
        }
    }

    fun load(ctx: Context, bg: Bg): LoadedBg {
        val full = ctx.assets.open("bg/${bg.id}.jpg").use { BitmapFactory.decodeStream(it) }
        return LoadedBg(bg, full.asImageBitmap(), blur(full).asImageBitmap())
    }

    fun thumb(ctx: Context, bg: Bg): ImageBitmap {
        val o = BitmapFactory.Options().apply { inSampleSize = 4; inPreferredConfig = Bitmap.Config.RGB_565 }
        return ctx.assets.open("bg/${bg.id}.jpg").use { BitmapFactory.decodeStream(it, null, o)!! }.asImageBitmap()
    }

    /** Downscale to 160x90 and box-blur three times (≈ gaussian). Cheap even on a 1 GB TV. */
    private fun blur(src: Bitmap): Bitmap {
        val w = 160; val h = 90
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(3) { boxPass(px, tmp, w, h, 3, true); boxPass(tmp, px, w, h, 3, false) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        small.recycle()
        return out
    }

    private fun boxPass(inp: IntArray, out: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        for (line in 0 until lines) {
            for (i in 0 until len) {
                var rs = 0; var gs = 0; var bs = 0; var n = 0
                for (k in -r..r) {
                    val j = (i + k).coerceIn(0, len - 1)
                    val p = if (horizontal) inp[line * w + j] else inp[j * w + line]
                    rs += (p shr 16) and 0xff; gs += (p shr 8) and 0xff; bs += p and 0xff; n++
                }
                val idx = if (horizontal) line * w + i else i * w + line
                out[idx] = (0xff shl 24) or ((rs / n) shl 16) or ((gs / n) shl 8) or (bs / n)
            }
        }
    }
}
