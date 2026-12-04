package com.mytvhome.adb

import android.content.Context
import android.util.Log
import com.mytvhome.Store
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The only user of the debugging connection (lives in the `:homekey` process). Exposes exactly two things:
 * closing named background apps, and pressing remote keys. Nothing else can reach the shell.
 */
class ShellBridge(private val ctx: Context) {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var keys: AdbStream? = null
    @Volatile private var lastKeyAt = 0L

    /** "ok", "unavailable" (network debugging off), "not_allowed" (prompt declined / not answered). */
    private fun setState(s: String) { Store.write(ctx, "adb_state", s) }

    /** Close these packages if they are in the background, then all other cached processes. Blocking. */
    fun closeApps(packages: Collection<String>): Boolean {
        val safe = packages.filter { PKG.matches(it) }
        val cmd = (safe.map { "cmd activity kill --user 0 $it" } + "cmd activity kill-all" + "echo done").joinToString("; ")
        return try {
            val out = AdbStream.shell(ctx, cmd).run { try { readAll() } finally { close() } }
            setState("ok")
            out.contains("done")
        } catch (e: AdbException) {
            setState(if (e.reason == AdbException.Reason.Unavailable) "unavailable" else "not_allowed")
            Log.w(TAG, "close apps: ${e.message}")
            false
        }
    }

    /** Press a remote key (async). Starts the key helper on first use, stops it after 10 idle minutes. */
    fun key(code: Int) {
        lastKeyAt = System.currentTimeMillis()
        worker.execute {
            try {
                val s = keys?.takeIf { !it.closed } ?: start()
                s.write("$code\n")
            } catch (e: Exception) {
                keys?.close(); keys = null
                if (e is AdbException) setState(if (e.reason == AdbException.Reason.Unavailable) "unavailable" else "not_allowed")
                Log.w(TAG, "key $code: ${e.message}")
            }
        }
    }

    private fun start(): AdbStream {
        val apk = ctx.applicationInfo.sourceDir
        require(APK.matches(apk)) { "unexpected apk path" }
        val s = AdbStream.shell(ctx, "CLASSPATH=$apk exec app_process /system/bin ${KeyInjector::class.java.name}")
        s.noTimeout()
        keys = s
        setState("ok")
        thread(name = "adb-keys", isDaemon = true) { s.pump { Log.i(TAG, "key helper: $it") } }
        thread(name = "adb-keys-idle", isDaemon = true) {
            while (!s.closed) {
                Thread.sleep(60_000)
                if (System.currentTimeMillis() - lastKeyAt > 10 * 60_000L) { s.close(); if (keys === s) keys = null }
            }
        }
        return s
    }

    fun stop() { keys?.close(); keys = null; worker.shutdownNow() }

    companion object {
        private const val TAG = "TvHomeAdb"
        private val PKG = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""")
        private val APK = Regex("""^/data/app/[A-Za-z0-9_.~=/+-]+\.apk$""")
        fun state(ctx: Context) = Store.read(ctx, "adb_state")?.trim()
    }
}
