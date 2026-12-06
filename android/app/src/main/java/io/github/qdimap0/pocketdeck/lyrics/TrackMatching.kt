package io.github.qdimap0.pocketdeck.lyrics

import kotlin.math.abs

/** Cleans Spotify-style titles so lyric databases can find them. */
object TrackNormalizer {
    // "Song - Remastered 2011", "Song - Radio Edit", "Song - Live at Wembley"
    private val dashSuffix = Regex(
        """\s+[-–—]\s+(\d{4}\s+)?(remaster(ed)?|live|radio edit|single version|album version|mono|stereo|bonus track|edit|version|mix|acoustic|demo|from\s).*$""",
        RegexOption.IGNORE_CASE
    )

    // "Song (feat. X)", "Song [Remastered]", "Song (with Y)"
    private val bracketJunk = Regex(
        """\s*[(\[](feat\.?|ft\.?|with|prod\.?|remaster(ed)?|\d{4}\s+remaster(ed)?|radio edit|live)\b[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE
    )

    private val artistSplit = Regex("""\s*(,|&|;|\sfeat\.?\s|\sft\.?\s|\sx\s|\swith\s)\s*""", RegexOption.IGNORE_CASE)

    fun cleanTitle(title: String): String {
        val cleaned = title.replace(dashSuffix, "").replace(bracketJunk, "").trim()
        return cleaned.ifEmpty { title.trim() }
    }

    fun primaryArtist(artist: String): String =
        artist.split(artistSplit).firstOrNull { it.isNotBlank() }?.trim() ?: artist.trim()
}

/** A search result from lrclib, reduced to what matters for picking the best match. */
data class LyricsCandidate(
    val id: Long,
    val durationSec: Double,
    val hasSynced: Boolean,
    val hasPlain: Boolean,
    val instrumental: Boolean,
)

object LrclibMatcher {
    private const val TOLERANCE_SEC = 3.0

    /**
     * Prefers results whose length matches the song (within a few seconds),
     * then synced over plain, then the closest duration. Returns null if nothing usable.
     */
    fun pickBest(candidates: List<LyricsCandidate>, targetSec: Double?): LyricsCandidate? {
        val usable = candidates.filter { it.hasSynced || it.hasPlain || it.instrumental }
        if (usable.isEmpty()) return null

        val pool = if (targetSec != null && targetSec > 0) {
            usable.filter { abs(it.durationSec - targetSec) <= TOLERANCE_SEC }
        } else {
            usable
        }
        if (pool.isEmpty()) return null // wrong version of the song: timings would be off

        return pool.sortedWith(
            compareByDescending<LyricsCandidate> { it.hasSynced }
                .thenBy { if (targetSec != null) abs(it.durationSec - targetSec) else 0.0 }
        ).first()
    }
}
