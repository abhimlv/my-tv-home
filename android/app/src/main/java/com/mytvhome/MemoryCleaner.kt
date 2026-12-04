package com.mytvhome

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.session.PlaybackState
import android.util.Log
import com.mytvhome.adb.ShellBridge

/**
 * Closes apps waiting in the background. This TV refuses Android's app-level "kill background processes" call
 * (every package is reported invalid), so the work is done through TV Home's debugging connection
 * ([ShellBridge]) with the system's own `cmd activity kill` (which, like the app call, only closes apps that
 * are not in use) followed by `cmd activity kill-all` (idle cached processes). Candidates are user-launchable
 * apps only; TV Home, voice search, the remote service and the TV's own components are never targeted.
 */
object MemoryCleaner {
    data class Result(val ok: Boolean, val freedMb: Int, val availableMb: Int, val at: Long = System.currentTimeMillis())

    private val NEVER = setOf("com.mytvhome", "com.google.android.katniss", "com.google.android.tv.remote.service")
    private val NEVER_PREFIX = listOf("com.mediatek.", "com.android.", "android")

    fun availableMb(ctx: Context): Int {
        val mi = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        return (mi.availMem / (1024 * 1024)).toInt()
    }

    /** Packages that are playing media right now (never closed). Needs notification access; empty otherwise. */
    private fun playing(ctx: Context): Set<String> = Media.controllers(ctx)
        .filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }.map { it.packageName }.toSet()

    private fun candidates(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val out = HashSet<String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), PackageManager.MATCH_ALL)
                .forEach { out += it.activityInfo.packageName }
        }
        return out.filter { p -> p !in NEVER && NEVER_PREFIX.none { p == it || p.startsWith(it) } }.toSet()
    }

    /** Close background apps except [keep]. Blocking (a few seconds); call off the main thread. */
    fun clean(ctx: Context, shell: ShellBridge, keep: Set<String>): Result {
        val before = availableMb(ctx)
        val ok = shell.closeApps(candidates(ctx) - keep - playing(ctx))
        Thread.sleep(1200)                                     // let memory return
        val after = availableMb(ctx)
        Log.i("TvHomeMem", "clean ok=$ok kept=${keep.ifEmpty { setOf("nothing") }}: $before -> $after MB available")
        return Result(ok, (after - before).coerceAtLeast(0), after)
    }

    // Shared with the UI: the auto-clean switch (UI writes) and the last result (both write; last wins).
    fun autoEnabled(ctx: Context) = Store.read(ctx, "autoclean")?.trim() != "0"
    fun setAuto(ctx: Context, on: Boolean) = Store.write(ctx, "autoclean", if (on) "1" else "0")

    fun saveLast(ctx: Context, r: Result, why: String) =
        Store.write(ctx, "mem_last", "${r.at} ${if (r.ok) r.freedMb else -1} ${r.availableMb} $why")

    /** Last clean: time, MB freed (-1 = could not run), reason ("now", "standby", "screensaver"). */
    data class Last(val at: Long, val freedMb: Int, val why: String)

    fun last(ctx: Context): Last? {
        val p = Store.read(ctx, "mem_last")?.trim()?.split(' ', limit = 4) ?: return null
        if (p.size < 4) return null
        return Last(p[0].toLongOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[3])
    }
}
