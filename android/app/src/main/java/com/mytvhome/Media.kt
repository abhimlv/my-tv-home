package com.mytvhome

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/**
 * Exists only so Android lets TV Home see media sessions (what is playing, play/pause). Android ties that
 * permission to "notification access"; this listener ignores every notification (no callbacks implemented).
 */
class MediaListener : NotificationListenerService()

data class NowPlaying(
    val pkg: String,
    val title: String,
    val subtitle: String,
    val playing: Boolean,
    val art: Bitmap?,
    val canSkip: Boolean,
)

object Media {
    fun listener(ctx: Context) = ComponentName(ctx, MediaListener::class.java)

    fun accessGranted(ctx: Context) = ctx.packageName in NotificationManagerCompat.getEnabledListenerPackages(ctx)

    fun controllers(ctx: Context): List<MediaController> = runCatching {
        ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(listener(ctx))
    }.getOrDefault(emptyList())

    /** The session worth showing: one that is playing, else a paused one with a title. */
    fun pick(list: List<MediaController>): MediaController? {
        fun st(c: MediaController) = c.playbackState?.state
        val usable = list.filter { it.packageName != "com.mytvhome" && !it.metadata?.title().isNullOrBlank() }
        return usable.firstOrNull { st(it) == PlaybackState.STATE_PLAYING || st(it) == PlaybackState.STATE_BUFFERING }
            ?: usable.firstOrNull { st(it) == PlaybackState.STATE_PAUSED }
    }

    fun snapshot(c: MediaController): NowPlaying {
        val m = c.metadata
        val st = c.playbackState
        val art = m?.let { it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: it.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) }?.let(::shrink)
        val sub = listOfNotNull(m?.getString(MediaMetadata.METADATA_KEY_ARTIST), m?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)).firstOrNull { it.isNotBlank() } ?: ""
        return NowPlaying(
            c.packageName, m?.title().orEmpty(), sub,
            st?.state == PlaybackState.STATE_PLAYING || st?.state == PlaybackState.STATE_BUFFERING,
            art, (st?.actions ?: 0L) and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
        )
    }

    private fun MediaMetadata.title(): String? =
        getString(MediaMetadata.METADATA_KEY_TITLE) ?: getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)

    /** Never keep the app's full-size artwork. */
    private fun shrink(b: Bitmap): Bitmap {
        val s = 192f / maxOf(b.width, b.height)
        return if (s >= 1f) b.copy(Bitmap.Config.ARGB_8888, false)
        else Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }

    fun playPause(c: MediaController) {
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        if (playing) c.transportControls.pause() else c.transportControls.play()
    }

    /** Bring the playing app to the front. */
    fun open(ctx: Context, c: MediaController) {
        val pi = c.sessionActivity
        if (pi != null) runCatching { pi.send(); return }
        val pm = ctx.packageManager
        (pm.getLeanbackLaunchIntentForPackage(c.packageName) ?: pm.getLaunchIntentForPackage(c.packageName))
            ?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
