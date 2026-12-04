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

/** One launchable app as discovered on this device (never a guessed ID). */
data class TvApp(
    val pkg: String,
    val component: ComponentName,
    val label: String,
    val banner: ImageBitmap,
    val isBanner: Boolean,
)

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

object Apps {
    private const val BANNER_W = 240
    private const val BANNER_H = 135

    fun discover(ctx: Context): List<TvApp> {
        val pm = ctx.packageManager
        val seen = LinkedHashMap<String, ResolveInfo>()
        fun add(category: String) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (ri in pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)) {
                val p = ri.activityInfo.packageName
                if (p != ctx.packageName && p !in seen) seen[p] = ri
            }
        }
        add(Intent.CATEGORY_LEANBACK_LAUNCHER)   // TV-native entries take priority
        return seen.values.map { ri ->
            val ai = ri.activityInfo
            val banner: Drawable? = ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm)
            val bmp = render(banner ?: ai.loadIcon(pm), banner != null)
            TvApp(ai.packageName, ComponentName(ai.packageName, ai.name),
                ri.loadLabel(pm).toString(), bmp.asImageBitmap(), banner != null)
        }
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

    /** Apply the saved order; unknown/new apps go after known streaming apps. */
    fun ordered(apps: List<TvApp>, saved: List<String>): List<TvApp> {
        val byPkg = apps.associateBy { it.pkg }
        val out = ArrayList<TvApp>()
        for (p in saved) byPkg[p]?.let { if (it !in out) out += it }
        for (p in DEFAULT_ORDER) byPkg[p]?.let { if (it !in out) out += it }
        apps.sortedBy { it.label.lowercase() }.forEach { if (it !in out) out += it }
        return out
    }

    fun launch(ctx: Context, app: TvApp): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            .setComponent(app.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        true
    } catch (e: Exception) {
        val fallback = ctx.packageManager.getLeanbackLaunchIntentForPackage(app.pkg)
            ?: ctx.packageManager.getLaunchIntentForPackage(app.pkg)
        if (fallback != null) { ctx.startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } else false
    }
}
