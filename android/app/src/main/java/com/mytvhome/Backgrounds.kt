package com.mytvhome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONArray
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A background photo: bundled (credited, free licence) or a family photo sent from a phone ([user]). */
data class Bg(val id: String, val name: String, val credit: String, val user: Boolean = false) {
    /** Credit line shown on the home screen. */
    val creditLine get() = if (user) "$name  ·  $credit" else "$name  ·  Photo: $credit"
}

/** A loaded background: full image plus a tiny pre-blurred copy for the "frosted glass" panels. */
class LoadedBg(val bg: Bg, val image: ImageBitmap, val blurred: ImageBitmap)

object Backgrounds {
    /** Family photos first (newest first), then the bundled set. */
    fun list(ctx: Context): List<Bg> = Photos.list(ctx).map { userBg(it) } + bundled(ctx)

    fun bundled(ctx: Context): List<Bg> {
        val a = JSONArray(ctx.assets.open("bg/manifest.json").bufferedReader().use { it.readText() })
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Bg(o.getString("file").removeSuffix(".jpg"), o.getString("name"), o.getString("credit"))
        }
    }

    private fun userBg(p: UserPhoto): Bg {
        val day = Instant.ofEpochMilli(p.added).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM"))
        return Bg(p.id, "Family photo · $day", "from ${p.from}", user = true)
    }

    /** Full-size bitmap (1280x720). Usable from any process. */
    fun decode(ctx: Context, bg: Bg): Bitmap =
        if (bg.user) BitmapFactory.decodeFile(Photos.file(ctx, bg.id).path)
        else ctx.assets.open("bg/${bg.id}.jpg").use { BitmapFactory.decodeStream(it) }

    fun load(ctx: Context, bg: Bg): LoadedBg {
        val full = decode(ctx, bg)
        return LoadedBg(bg, full.asImageBitmap(), blur(full).asImageBitmap())
    }

    fun thumbBitmap(ctx: Context, bg: Bg): Bitmap {
        val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        return if (bg.user) BitmapFactory.decodeFile(Photos.thumbFile(ctx, bg.id).path, o)
        else ctx.assets.open("bg/${bg.id}.jpg").use { BitmapFactory.decodeStream(it, null, o.apply { inSampleSize = 4 })!! }
    }

    fun thumb(ctx: Context, bg: Bg): ImageBitmap = thumbBitmap(ctx, bg).asImageBitmap()

    /** Downscale to 160x90 and box-blur (≈ gaussian). Cheap even on a 1 GB TV. */
    fun blur(src: Bitmap): Bitmap {
        val small = Bitmap.createScaledBitmap(src, 160, 90, true)
        return blurSmall(small).also { if (small !== src) small.recycle() }
    }

    /** Box-blur an already small bitmap three times; returns a new bitmap. */
    fun blurSmall(small: Bitmap): Bitmap {
        val w = small.width; val h = small.height
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(3) { boxPass(px, tmp, w, h, 3, true); boxPass(tmp, px, w, h, 3, false) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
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
