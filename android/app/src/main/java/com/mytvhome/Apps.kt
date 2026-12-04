package com.mytvhome

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Something the dock can open: an installed app or a TV input. [key] is the package name for apps and
 * `input:<id>` for inputs; it is what order/hidden preferences store.
 */
data class Launchable(
    val key: String,
    val label: String,
    val ri: ResolveInfo? = null,
    val input: Inputs.TvInput? = null,
) {
    val component: ComponentName? get() = ri?.activityInfo?.let { ComponentName(it.packageName, it.name) }
}

/** A launchable with its banner rendered for the TV UI. */
data class TvApp(
    val pkg: String,
    val label: String,
    val banner: ImageBitmap,
    val isBanner: Boolean,
    val target: Launchable,
) {
    val isInput get() = target.input != null
    val dim get() = target.input?.connected == false
}

/** Streaming apps first by default; the user can reorder or hide anything afterwards. */
private val DEFAULT_ORDER = listOf(
    "com.netflix.ninja",
    "com.google.android.youtube.tv",
    "com.amazon.amazonvideo.livingroom",
    "in.startv.hotstar",
    "com.graymatrix.did",
    "com.tataskymore.open.uat",
    "com.google.android.youtube.tvmusic",
    "com.google.android.videos",
)

/** Device demo / firmware utilities that are hidden until the user chooses to show them. */
val DEFAULT_HIDDEN = setOf(
    "com.smartdevice.common.demonow",
    "com.airoha.ble.ota",
)

/** New inputs are placed after this many dock items, so they are visible without scrolling. */
private const val INPUTS_AT = 4

object Apps {
    const val BANNER_W = 240
    const val BANNER_H = 135
    const val INPUT_PREFIX = "input:"

    /** Apps + inputs without drawing anything (cheap; also used by the phone server). */
    fun launchables(ctx: Context): List<Launchable> {
        val pm = ctx.packageManager
        val seen = LinkedHashMap<String, ResolveInfo>()
        for (ri in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), PackageManager.MATCH_ALL)) {
            val p = ri.activityInfo.packageName
            if (p != ctx.packageName && p !in seen) seen[p] = ri
        }
        val apps = seen.values.map { Launchable(it.activityInfo.packageName, it.loadLabel(pm).toString(), ri = it) }
        val inputs = Inputs.list(ctx).map { Launchable(INPUT_PREFIX + it.id, it.label, input = it) }
        return apps + inputs
    }

    fun discover(ctx: Context): List<TvApp> = launchables(ctx).map { l ->
        val (bmp, isBanner) = bannerBitmap(ctx, l)
        TvApp(l.key, l.label, bmp.asImageBitmap(), isBanner, l)
    }

    /** 240x135 banner: the app's TV banner, its icon on a tile, or a drawn input tile. */
    fun bannerBitmap(ctx: Context, l: Launchable): Pair<Bitmap, Boolean> {
        l.input?.let { return Inputs.banner(it.label, it.type, BANNER_W, BANNER_H) to true }
        val pm = ctx.packageManager
        val ai = l.ri!!.activityInfo
        val banner: Drawable? = ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm)
        return render(banner ?: ai.loadIcon(pm), banner != null) to (banner != null)
    }

    private fun render(d: Drawable, isBanner: Boolean): Bitmap {
        val b = Bitmap.createBitmap(BANNER_W, BANNER_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        if (isBanner) {
            d.setBounds(0, 0, BANNER_W, BANNER_H)
        } else {                                   // icon centred in a banner-shaped tile
            val s = (BANNER_H * 0.62f).toInt()
            val l = (BANNER_W - s) / 2; val t = (BANNER_H - s) / 2 - 10
            d.setBounds(l, t, l + s, t + s)
        }
        d.draw(c)
        return b
    }

    /** Saved order first, then default streaming apps, then the rest by name. New inputs go near the front. */
    fun <T> ordered(items: List<T>, saved: List<String>, key: (T) -> String, label: (T) -> String): List<T> {
        val byKey = items.associateBy(key)
        val out = ArrayList<T>()
        for (p in saved) byKey[p]?.let { if (it !in out) out += it }
        for (p in DEFAULT_ORDER) byKey[p]?.let { if (it !in out) out += it }
        val newInputs = items.filter { key(it).startsWith(INPUT_PREFIX) && it !in out }.sortedBy(label)
        items.sortedBy { label(it).lowercase() }.forEach { if (it !in out && it !in newInputs) out += it }
        out.addAll(INPUTS_AT.coerceAtMost(out.size), newInputs)
        return out
    }

    fun launch(ctx: Context, l: Launchable): Boolean {
        l.input?.let { return Inputs.launch(ctx, it.id) }
        val pkg = l.key
        return try {
            ctx.startActivity(Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(l.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
            true
        } catch (e: Exception) {
            val fallback = ctx.packageManager.getLeanbackLaunchIntentForPackage(pkg)
                ?: ctx.packageManager.getLaunchIntentForPackage(pkg)
            if (fallback != null) { ctx.startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } else false
        }
    }
}
