package io.github.qdimap0.pocketdeck.lyrics

/** A word inside a synced line, with the moment it starts being sung. */
data class LyricWord(val timeMs: Long, val text: String)

/**
 * One synced line. [words] is filled only when the source has word-level timing
 * (enhanced LRC); otherwise word timing is estimated, see [WordTiming].
 */
data class LyricLine(val timeMs: Long, val text: String, val words: List<LyricWord>? = null)

sealed interface Lyrics {
    /** Time-synced lines (LRC). */
    data class Synced(val lines: List<LyricLine>) : Lyrics

    /** Text without timings. */
    data class Plain(val lines: List<String>) : Lyrics

    data object Instrumental : Lyrics

    data object NotFound : Lyrics

    /** Network problem; worth retrying later, never cached. */
    data class Error(val message: String) : Lyrics
}
