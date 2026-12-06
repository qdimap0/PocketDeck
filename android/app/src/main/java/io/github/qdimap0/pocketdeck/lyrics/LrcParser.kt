package io.github.qdimap0.pocketdeck.lyrics

/** Parser for the LRC format used by lrclib: "[01:23.45]line text". */
object LrcParser {
    private val timeTag = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val wordTag = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val offsetTag = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    fun parse(lrc: String): List<LyricLine> {
        var offsetMs = 0L
        val result = mutableListOf<LyricLine>()

        for (raw in lrc.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            val offset = offsetTag.find(line)
            if (offset != null) {
                offsetMs = offset.groupValues[1].toLongOrNull() ?: 0L
                continue
            }

            // A line may carry several leading time tags: "[00:12.00][01:30.00]Chorus".
            val times = mutableListOf<Long>()
            var index = 0
            while (true) {
                val m = timeTag.find(line, index) ?: break
                if (m.range.first != index) break
                val minutes = m.groupValues[1].toLong()
                val seconds = m.groupValues[2].toLong()
                val fraction = m.groupValues[3]
                val millis = when (fraction.length) {
                    0 -> 0L
                    1 -> fraction.toLong() * 100
                    2 -> fraction.toLong() * 10
                    else -> fraction.take(3).toLong()
                }
                times += minutes * 60_000 + seconds * 1_000 + millis
                index = m.range.last + 1
            }
            if (times.isEmpty()) continue // metadata tags like [ar:...] or junk

            val rest = line.substring(index)
            // Enhanced LRC: "<00:12.50>word <00:12.90>word" carries word-level timing.
            val wordTags = wordTag.findAll(rest).toList()
            val text = rest.replace(wordTag, "").replace(Regex("\\s+"), " ").trim()
            val words = if (wordTags.isEmpty()) null else parseWords(rest, offsetMs)
            // Positive [offset:] shows lyrics earlier.
            times.forEach { result += LyricLine((it - offsetMs).coerceAtLeast(0L), text, words) }
        }
        return result.sortedBy { it.timeMs }
    }

    private fun parseWords(rest: String, offsetMs: Long): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        val tags = wordTag.findAll(rest).toList()
        tags.forEachIndexed { i, m ->
            val end = if (i + 1 < tags.size) tags[i + 1].range.first else rest.length
            val chunk = rest.substring(m.range.last + 1, end).trim()
            if (chunk.isEmpty()) return@forEachIndexed
            val t = toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3]) - offsetMs
            // A tag may cover several space-separated words: they share its start time.
            chunk.split(' ').filter { it.isNotBlank() }.forEach { words += LyricWord(t.coerceAtLeast(0L), it) }
        }
        return words
    }

    private fun toMillis(min: String, sec: String, fraction: String): Long {
        val millis = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.take(3).toLong()
        }
        return min.toLong() * 60_000 + sec.toLong() * 1_000 + millis
    }

    /** Index of the line being sung at [positionMs], or -1 before the first line. */
    fun currentIndex(lines: List<LyricLine>, positionMs: Long): Int {
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }
}
