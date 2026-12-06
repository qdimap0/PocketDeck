package io.github.qdimap0.pocketdeck.lyrics

/**
 * Word timing for the karaoke effect. Uses real word timestamps when the lyrics have them,
 * otherwise spreads the line's duration over its words by length (longer words take longer).
 */
object WordTiming {
    /** Typical pace of singing, used when the next line is far away (instrumental break). */
    private const val MS_PER_CHAR = 75L
    private const val MIN_LINE_MS = 400L

    /**
     * Start time of each word of [line]. [nextLineMs] is when the next line starts
     * (null for the last line).
     */
    fun words(line: LyricLine, nextLineMs: Long?): List<LyricWord> {
        line.words?.takeIf { it.isNotEmpty() }?.let { return it }
        val tokens = line.text.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val chars = tokens.sumOf { it.length + 1 }
        val natural = chars * MS_PER_CHAR + 300
        val gap = nextLineMs?.minus(line.timeMs)
        // Finish a little before the next line; don't stretch over long instrumental gaps.
        val duration = when {
            gap == null -> natural
            gap <= 0 -> MIN_LINE_MS
            else -> minOf((gap * 0.9).toLong(), natural * 13 / 10).coerceAtLeast(MIN_LINE_MS)
        }

        var acc = 0L
        return tokens.map { token ->
            val start = line.timeMs + duration * acc / chars
            acc += token.length + 1
            LyricWord(start, token)
        }
    }

    /** How "lit" a word is at [positionMs]: 0 not yet, 1 fully sung, fading over [fadeMs]. */
    fun progress(word: LyricWord, positionMs: Long, fadeMs: Long = 220L): Float =
        ((positionMs - word.timeMs).toFloat() / fadeMs).coerceIn(0f, 1f)
}
