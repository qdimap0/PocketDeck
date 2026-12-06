package io.github.qdimap0.pocketdeck.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import io.github.qdimap0.pocketdeck.lyrics.Lyrics
import io.github.qdimap0.pocketdeck.media.PlaybackInfo
import kotlinx.coroutines.delay

sealed interface LyricsState {
    data object Idle : LyricsState
    data object Loading : LyricsState
    data class Ready(val lyrics: Lyrics) : LyricsState
}

/** Playback position that ticks while playing. */
@Composable
fun rememberPlaybackPosition(playback: PlaybackInfo?): State<Long> =
    produceState(initialValue = playback?.currentPosition() ?: 0L, playback) {
        while (true) {
            value = playback?.currentPosition() ?: 0L
            if (playback?.isPlaying != true) break
            delay(50)
        }
    }
