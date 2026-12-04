package com.mytvhome.phone

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.util.Log
import com.mytvhome.Apps
import com.mytvhome.Backgrounds
import com.mytvhome.Media
import com.mytvhome.Photos
import com.mytvhome.Prefs
import com.mytvhome.Store
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** What the phone may ask the TV to do; implemented by the Home-button service. */
interface TvControl {
    fun goHome()
    fun back()
    fun setSleep(minutes: Int)
    fun sleepAt(): Long
    fun showMessage(from: String, text: String)
    fun showPhoto(id: String)
    /** Remote key via the TV's debugging connection (arrows, OK, Back, Home). */
    fun pressKey(code: Int)
}

/**
 * A tiny HTTP/1.1 server for the family phone page, LAN only. Runs inside the `:homekey` process (already
 * always running, so no extra process or memory). Each request uses its own connection (Connection: close).
 *
 * Protections: home-network peers only; Host must be an IP literal (blocks DNS rebinding); every API call
 * needs the X-TVHome header (blocks cross-site form/fetch without a CORS pre-flight, which we never grant)
 * and a paired phone's token; small body limits; at most 3 requests at a time.
 */
class PhoneServer(private val ctx: Context, private val tv: TvControl) {
    @Volatile private var socket: ServerSocket? = null
    private var pool: ThreadPoolExecutor? = null
    @Volatile private var badPairs = 0

    fun start() {
        if (socket != null) return
        val p = ThreadPoolExecutor(1, 3, 30, TimeUnit.SECONDS, ArrayBlockingQueue(6)).also { pool = it }
        thread(name = "phone-accept", isDaemon = true) {
            val ss = try {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(Pairing.PORT), 16) }
            } catch (e: IOException) { Log.w(TAG, "cannot listen on ${Pairing.PORT}: ${e.message}"); return@thread }
            socket = ss
            Log.i(TAG, "listening on ${Pairing.PORT}")
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (e: IOException) { break }
                if (!lan(c.inetAddress)) { runCatching { c.close() }; continue }
                try { p.execute { serve(c) } } catch (e: RejectedExecutionException) { runCatching { c.close() } }
            }
        }
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        pool?.shutdownNow(); pool = null
    }

    private fun lan(a: InetAddress) = a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
        (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)      // IPv6 unique-local

    // ---- HTTP plumbing -------------------------------------------------------------------------------

    private class HttpError(val status: Int, msg: String) : Exception(msg)

    private class Req(
        val method: String, val path: String, val query: Map<String, String>,
        val headers: Map<String, String>, val body: ByteArray,
    ) {
        fun json(): JSONObject = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrElse { throw HttpError(400, "Bad JSON") }
    }

    private class Res(val status: Int, val type: String, val body: ByteArray, val cache: Boolean = false)

    private fun json(o: JSONObject, status: Int = 200) = Res(status, "application/json; charset=utf-8", o.toString().toByteArray())
    private fun ok() = json(JSONObject().put("ok", true))

    private fun serve(s: Socket) {
        s.use { sock ->
            sock.soTimeout = 20_000
            val out = sock.getOutputStream()
            val res = try {
                val req = read(BufferedInputStream(sock.getInputStream())) ?: return
                route(req)
            } catch (e: HttpError) {
                json(JSONObject().put("error", e.message), e.status)
            } catch (e: IllegalArgumentException) {
                json(JSONObject().put("error", e.message ?: "Bad request"), 400)
            } catch (e: Exception) {
                Log.w(TAG, "request failed", e)
                json(JSONObject().put("error", "TV error"), 500)
            }
            val head = StringBuilder()
                .append("HTTP/1.1 ").append(res.status).append(' ').append(reason(res.status)).append("\r\n")
                .append("Content-Type: ").append(res.type).append("\r\n")
                .append("Content-Length: ").append(res.body.size).append("\r\n")
                .append("Connection: close\r\n")
                .append(if (res.cache) "Cache-Control: private, max-age=3600\r\n" else "Cache-Control: no-store\r\n")
                .append("X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\n")
                .append("Content-Security-Policy: default-src 'self'; img-src 'self' blob:; style-src 'self'; script-src 'self'; ")
                .append("connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\r\n")
            runCatching { out.write(head.toString().toByteArray(Charsets.ISO_8859_1)); out.write(res.body); out.flush() }
        }
    }

    private fun reason(s: Int) = when (s) { 200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Payload Too Large"; 431 -> "Headers Too Large"; else -> "Error" }

    private fun read(inp: InputStream): Req? {
        val head = ByteArrayOutputStream()
        var last = 0
        while (true) {
            val b = inp.read()
            if (b < 0) return null
            head.write(b)
            last = (last shl 8) or b
            if (last == 0x0d0a0d0a) break
            if (head.size() > 16_384) throw HttpError(431, "Headers too large")
        }
        val lines = head.toString("ISO-8859-1").split("\r\n")
        val first = lines[0].split(' ')
        if (first.size < 3) throw HttpError(400, "Bad request line")
        val headers = lines.drop(1).filter { ':' in it }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val target = first[1]
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        if (headers.containsKey("transfer-encoding")) throw HttpError(400, "Chunked bodies not supported")
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val limit = if (path == "/api/photo") 12 * 1024 * 1024 else 64 * 1024
        if (len < 0 || len > limit) throw HttpError(413, "Too large")
        val body = ByteArray(len)
        var off = 0
        while (off < len) { val n = inp.read(body, off, len - off); if (n < 0) throw HttpError(400, "Short body"); off += n }
        return Req(first[0], path, query, headers, body)
    }

    // ---- Routes --------------------------------------------------------------------------------------

    private val ipHost = Regex("^(\\d{1,3}\\.){3}\\d{1,3}(:\\d{1,5})?$|^\\[[0-9a-fA-F:.]+](:\\d{1,5})?$|^localhost(:\\d{1,5})?$")

    private fun route(r: Req): Res {
        if (!ipHost.matches(r.headers["host"] ?: "")) throw HttpError(403, "Use the TV's IP address")
        if (!r.path.startsWith("/api/")) return static(r)
        if (r.headers["x-tvhome"] != "1") throw HttpError(403, "Forbidden")
        if (r.path == "/api/pair") return pair(r)
        val token = r.headers["authorization"]?.removePrefix("Bearer ")?.trim().orEmpty()
        val phone = Pairing.check(ctx, token) ?: throw HttpError(401, "Not paired")
        fun post() { if (r.method != "POST") throw HttpError(405, "POST only") }
        return when (r.path) {
            "/api/state" -> state(phone)
            "/api/icon" -> icon(r.query["k"].orEmpty())
            "/api/art" -> art()
            "/api/thumb" -> thumb(r.query["id"].orEmpty())
            "/api/launch" -> { post(); launch(r.json().optString("k")) }
            "/api/key" -> { post(); key(r.json().optString("k")) }
            "/api/dpad" -> { post(); tv.pressKey(DPAD[r.json().optString("k")] ?: throw HttpError(400, "Unknown key")); ok() }
            "/api/sleep" -> { post(); tv.setSleep(r.json().optInt("m", 0).coerceIn(0, 240)); ok() }
            "/api/message" -> { post(); message(phone.name, r.json().optString("t")) }
            "/api/photo" -> { post(); photo(r, phone.name) }
            "/api/photo/show" -> { post(); val id = r.json().optString("id"); require(Photos.isValidId(id) || bundledIds().contains(id)) { "Unknown photo" }; tv.showPhoto(id); ok() }
            "/api/photo/bg" -> { post(); setBg(r.json().optString("id")) }
            "/api/photo/delete" -> { post(); if (!Photos.delete(ctx, r.json().optString("id"))) throw HttpError(404, "Not found"); Store.send(ctx, Store.ACTION_CHANGED); ok() }
            "/api/unpair" -> { post(); Pairing.remove(ctx, phone.id); ok() }
            else -> throw HttpError(404, "Not found")
        }
    }

    private fun static(r: Req): Res {
        if (r.method != "GET") throw HttpError(405, "GET only")
        val (file, type) = when (r.path) {
            "/", "/index.html" -> "index.html" to "text/html; charset=utf-8"
            "/app.js" -> "app.js" to "text/javascript; charset=utf-8"
            "/app.css" -> "app.css" to "text/css; charset=utf-8"
            else -> throw HttpError(404, "Not found")
        }
        return Res(200, type, ctx.assets.open("phone/$file").use { it.readBytes() })
    }

    private fun pair(r: Req): Res {
        if (r.method != "POST") throw HttpError(405, "POST only")
        val j = r.json()
        val token = Pairing.redeem(ctx, j.optString("code"), j.optString("name"))
        if (token == null) {
            // Too many wrong guesses: burn the current code; the TV must show a new one.
            if (++badPairs >= 5) { Pairing.clearCode(ctx); badPairs = 0 }
            throw HttpError(403, "This pairing code is wrong or expired. Open More › Phone remote on the TV for a new one.")
        }
        badPairs = 0
        Store.send(ctx, Store.ACTION_CHANGED)
        return json(JSONObject().put("token", token))
    }

    private fun state(phone: Pairing.Phone): Res {
        val prefs = Prefs(ctx, multiProcessRead = true)
        val hidden = prefs.hidden
        val items = Apps.ordered(Apps.launchables(ctx), prefs.order, { it.key }, { it.label }).filter { it.key !in hidden }
        val apps = JSONArray()
        items.forEach { apps.put(JSONObject().put("k", it.key).put("l", it.label).put("in", it.input != null)
            .put("off", it.input?.connected == false)) }
        val media = JSONObject().put("access", Media.accessGranted(ctx))
        Media.pick(Media.controllers(ctx))?.let(Media::snapshot)?.let { np ->
            val label = runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(np.pkg, 0)).toString() }.getOrDefault("")
            media.put("np", JSONObject().put("title", np.title).put("sub", np.subtitle).put("app", label)
                .put("playing", np.playing).put("art", np.art != null).put("skip", np.canSkip)
                .put("rev", (np.pkg + np.title).hashCode()))
        }
        val bgs = JSONArray()
        Backgrounds.list(ctx).forEach { bgs.put(JSONObject().put("id", it.id).put("n", it.name).put("user", it.user)) }
        return json(JSONObject()
            .put("you", phone.name)
            .put("apps", apps)
            .put("media", media)
            .put("sleepAt", tv.sleepAt()).put("now", System.currentTimeMillis())
            .put("bgs", bgs).put("bg", prefs.background).put("rotate", prefs.rotateDaily)
            .put("maxPhotos", Photos.MAX)
            .put("dpad", com.mytvhome.adb.ShellBridge.state(ctx) ?: "unknown"))
    }

    private fun cacheFile(dir: String, key: String, ext: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(ctx.cacheDir, dir).apply { mkdirs() }, "$h.$ext")
    }

    private fun icon(key: String): Res {
        val f = cacheFile("icons", key, "png")
        if (!f.exists()) {
            val l = Apps.launchables(ctx).firstOrNull { it.key == key } ?: throw HttpError(404, "No such app")
            val (bmp, _) = Apps.bannerBitmap(ctx, l)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        return Res(200, "image/png", f.readBytes(), cache = true)
    }

    private fun art(): Res {
        val np = Media.pick(Media.controllers(ctx))?.let(Media::snapshot) ?: throw HttpError(404, "Nothing playing")
        val a = np.art ?: throw HttpError(404, "No artwork")
        val bytes = ByteArrayOutputStream().also { a.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        return Res(200, "image/jpeg", bytes)
    }

    private fun bundledIds() = Backgrounds.bundled(ctx).map { it.id }.toSet()

    private fun thumb(id: String): Res {
        if (Photos.isValidId(id)) {
            val f = Photos.thumbFile(ctx, id)
            if (!f.exists()) throw HttpError(404, "Not found")
            return Res(200, "image/jpeg", f.readBytes(), cache = true)
        }
        val bg = Backgrounds.bundled(ctx).firstOrNull { it.id == id } ?: throw HttpError(404, "Not found")
        val f = cacheFile("thumbs", id, "jpg")
        if (!f.exists()) {
            val b = Backgrounds.thumbBitmap(ctx, bg)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            b.recycle()
        }
        return Res(200, "image/jpeg", f.readBytes(), cache = true)
    }

    private fun launch(key: String): Res {
        val l = Apps.launchables(ctx).firstOrNull { it.key == key } ?: throw HttpError(404, "That app is not on the TV")
        if (!Apps.launch(ctx, l)) throw HttpError(500, "Could not open ${l.label}")
        return ok()
    }

    private fun key(k: String): Res {
        val audio = ctx.getSystemService(AudioManager::class.java)
        fun vol(dir: Int) = audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        val media = { Media.pick(Media.controllers(ctx)) ?: throw HttpError(404, "Nothing is playing") }
        when (k) {
            "back" -> tv.back()
            "home" -> tv.goHome()
            "volup" -> vol(AudioManager.ADJUST_RAISE)
            "voldown" -> vol(AudioManager.ADJUST_LOWER)
            "mute" -> vol(AudioManager.ADJUST_TOGGLE_MUTE)
            "playpause" -> Media.playPause(media())
            "next" -> media().transportControls.skipToNext()
            "prev" -> media().transportControls.skipToPrevious()
            else -> throw HttpError(400, "Unknown key")
        }
        return ok()
    }

    private fun message(from: String, text: String): Res {
        val t = text.filter { it == '\n' || !it.isISOControl() }.trim().take(200)
        require(t.isNotEmpty()) { "Message is empty" }
        tv.showMessage(from, t)
        return ok()
    }

    private fun photo(r: Req, from: String): Res {
        val p = Photos.add(ctx, r.body, from)
        if (r.query["bg"] == "1") Store.write(ctx, "bg_request", p.id)
        Store.send(ctx, Store.ACTION_CHANGED)
        if (r.query["show"] == "1") tv.showPhoto(p.id)
        return json(JSONObject().put("id", p.id))
    }

    private fun setBg(id: String): Res {
        require(Photos.list(ctx).any { it.id == id } || id in bundledIds()) { "Unknown photo" }
        Store.write(ctx, "bg_request", id)
        Store.send(ctx, Store.ACTION_CHANGED)
        return ok()
    }

    companion object {
        private const val TAG = "TvHomePhone"
        private val DPAD = mapOf("up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "back" to 4, "home" to 3)
    }
}
