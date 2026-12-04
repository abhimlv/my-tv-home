package com.mytvhome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom
import kotlin.math.max
import kotlin.math.min

/** A family photo sent from a paired phone. Stored only on the TV, re-encoded (no EXIF/location). */
data class UserPhoto(val id: String, val added: Long, val from: String)

/**
 * Written only by the `:homekey` process (the phone server); the UI reads. Each photo is stored as a
 * 1280x720 JPEG ready to use as a background, plus a 320x180 thumbnail.
 */
object Photos {
    const val MAX = 30
    private const val W = 1280
    private const val H = 720
    private val ID = Regex("^u[0-9a-f]{16}$")

    private fun dir(ctx: Context) = File(ctx.filesDir, "photos").apply { mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "index.json")

    fun isValidId(id: String) = ID.matches(id)
    fun file(ctx: Context, id: String): File { require(isValidId(id)); return File(dir(ctx), "$id.jpg") }
    fun thumbFile(ctx: Context, id: String): File { require(isValidId(id)); return File(dir(ctx), "$id.t.jpg") }

    fun list(ctx: Context): List<UserPhoto> = runCatching {
        val a = JSONArray(index(ctx).readText())
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { UserPhoto(it.getString("id"), it.getLong("added"), it.optString("from", "Phone")) }
            .filter { isValidId(it.id) && file(ctx, it.id).exists() }
    }.getOrDefault(emptyList())

    private fun save(ctx: Context, list: List<UserPhoto>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("added", it.added).put("from", it.from)) }
        val tmp = File(dir(ctx), "index.json.tmp"); tmp.writeText(a.toString())
        if (!tmp.renameTo(index(ctx))) { index(ctx).delete(); tmp.renameTo(index(ctx)) }
    }

    /** Decode, orient, fit to 16:9 and store. Throws IllegalArgumentException with a user-facing message. */
    @Synchronized
    fun add(ctx: Context, bytes: ByteArray, from: String): UserPhoto {
        val existing = list(ctx)
        if (existing.size >= MAX) throw IllegalArgumentException("The TV already has $MAX photos. Delete some first.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalArgumentException("That file is not a photo the TV can read.")
        if (bounds.outWidth.toLong() * bounds.outHeight > 60_000_000L) throw IllegalArgumentException("Photo is too large.")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalArgumentException("That file is not a photo the TV can read.")
        val src = orient(decoded, bytes)
        val out = compose(src)
        src.recycle()

        val id = "u" + ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        file(ctx, id).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        val thumb = Bitmap.createScaledBitmap(out, 320, 180, true)
        thumbFile(ctx, id).outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        thumb.recycle(); out.recycle()
        val p = UserPhoto(id, System.currentTimeMillis(), from.take(40))
        save(ctx, listOf(p) + existing)
        return p
    }

    @Synchronized
    fun delete(ctx: Context, id: String): Boolean {
        if (!isValidId(id)) return false
        val list = list(ctx)
        if (list.none { it.id == id }) return false
        file(ctx, id).delete(); thumbFile(ctx, id).delete()
        save(ctx, list.filter { it.id != id })
        return true
    }

    private fun orient(b: Bitmap, bytes: ByteArray): Bitmap {
        val o = runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        val deg = when (o) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f }
        if (deg == 0f) return b
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg) }, true)
        if (r !== b) b.recycle()
        return r
    }

    /** Landscape photos are cropped to fill; portrait/square ones are shown whole over a blurred copy. */
    private fun compose(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val aspect = src.width.toFloat() / src.height
        if (aspect >= 1.45f) {
            c.drawBitmap(src, coverRect(src.width, src.height, W.toFloat() / H), Rect(0, 0, W, H), p)
        } else {
            val small = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
            Canvas(small).drawBitmap(src, coverRect(src.width, src.height, 16f / 9), Rect(0, 0, 160, 90), p)
            val blurred = Backgrounds.blurSmall(small)
            c.drawBitmap(blurred, null, Rect(0, 0, W, H), p)
            c.drawColor(0x73000000)
            small.recycle(); blurred.recycle()
            val s = min(W.toFloat() / src.width, H.toFloat() / src.height)
            val dw = src.width * s; val dh = src.height * s
            c.drawBitmap(src, null, RectF((W - dw) / 2, (H - dh) / 2, (W + dw) / 2, (H + dh) / 2), p)
        }
        return out
    }

    private fun coverRect(w: Int, h: Int, aspect: Float): Rect =
        if (w.toFloat() / h > aspect) { val cw = (h * aspect).toInt(); Rect((w - cw) / 2, 0, (w + cw) / 2, h) }
        else { val ch = (w / aspect).toInt(); Rect(0, (h - ch) / 2, w, (h + ch) / 2) }
}
