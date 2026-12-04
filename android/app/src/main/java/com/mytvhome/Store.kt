package com.mytvhome

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Small files shared between the UI process and the `:homekey` process (Home-button service, sleep timer,
 * phone server). SharedPreferences are not safe across processes, so cross-process state lives here,
 * written atomically (temp file + rename), each file with a single writer.
 */
object Store {
    /** Service -> UI: something changed (background request, photos, sleep timer); re-read the files. */
    const val ACTION_CHANGED = "com.mytvhome.STATE_CHANGED"
    /** UI -> service: set the sleep timer. Extra [EXTRA_MINUTES] (0 = off). */
    const val ACTION_SLEEP = "com.mytvhome.SET_SLEEP"
    const val EXTRA_MINUTES = "minutes"
    /** UI -> service: close background apps now (the user is on TV Home). */
    const val ACTION_CLEAN_NOW = "com.mytvhome.CLEAN_NOW"

    private fun dir(ctx: Context) = File(ctx.filesDir, "shared").apply { mkdirs() }

    fun read(ctx: Context, name: String): String? =
        File(dir(ctx), name).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }

    fun write(ctx: Context, name: String, text: String) {
        val d = dir(ctx)
        val tmp = File(d, "$name.${android.os.Process.myPid()}.tmp")
        tmp.writeText(text)
        val f = File(d, name)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun delete(ctx: Context, name: String) { File(dir(ctx), name).delete() }

    /** Wall-clock time (ms) at which the TV goes to standby; 0 = no sleep timer. Written by the service. */
    fun sleepAt(ctx: Context): Long = read(ctx, "sleep_at")?.trim()?.toLongOrNull() ?: 0L

    /** Background chosen from the phone, consumed by the UI. */
    fun takeBgRequest(ctx: Context): String? = read(ctx, "bg_request")?.trim()?.also { delete(ctx, "bg_request") }

    /** Same-app-only broadcast (the receivers are registered as not exported). */
    fun send(ctx: Context, action: String, build: Intent.() -> Unit = {}) =
        ctx.sendBroadcast(Intent(action).setPackage(ctx.packageName).apply(build))
}
