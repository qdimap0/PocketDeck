package io.github.qdimap0.pocketdeck.media

import android.graphics.Bitmap
import android.os.SystemClock

/** What is playing right now (taken from the player's media session). */
data class TrackInfo(
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val art: Bitmap?,
    val packageName: String,
) {
    /** Stable identity of the song, used for caching lyrics. */
    val key: String get() = "${artist.lowercase()}|${title.lowercase()}|${durationMs / 1000}"
}

/** Playback position snapshot. Position keeps moving between updates, so compute it on demand. */
data class PlaybackInfo(
    val isPlaying: Boolean,
    val positionMs: Long,
    /** SystemClock.elapsedRealtime() at which [positionMs] was valid. */
    val updateTimeMs: Long,
    val speed: Float,
) {
    fun currentPosition(now: Long = SystemClock.elapsedRealtime()): Long =
        if (!isPlaying) positionMs
        else (positionMs + (now - updateTimeMs) * speed).toLong().coerceAtLeast(0L)
}
