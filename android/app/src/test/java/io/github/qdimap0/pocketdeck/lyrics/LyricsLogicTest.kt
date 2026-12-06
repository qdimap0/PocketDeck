package io.github.qdimap0.pocketdeck.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsLogicTest {

    @Test
    fun parsesBasicLrc() {
        val lines = LrcParser.parse(
            """
            [ar:Someone]
            [00:01.50]First line
            [00:04.123]Second line
            [01:02]Third
            [01:05.00]
            """.trimIndent()
        )
        assertEquals(listOf(1500L, 4123L, 62000L, 65000L), lines.map { it.timeMs })
        assertEquals("First line", lines[0].text)
        assertEquals("", lines[3].text)
    }

    @Test
    fun parsesMultipleTagsAndOffset() {
        val lines = LrcParser.parse("[offset:+500]\n[00:10.00][00:30.00]Chorus\n[00:20.0]Verse")
        assertEquals(listOf(9500L, 19500L, 29500L), lines.map { it.timeMs })
        assertEquals(listOf("Chorus", "Verse", "Chorus"), lines.map { it.text })
    }

    @Test
    fun findsCurrentLine() {
        val lines = listOf(LyricLine(1000, "a"), LyricLine(2000, "b"), LyricLine(3000, "c"))
        assertEquals(-1, LrcParser.currentIndex(lines, 500))
        assertEquals(0, LrcParser.currentIndex(lines, 1000))
        assertEquals(1, LrcParser.currentIndex(lines, 2999))
        assertEquals(2, LrcParser.currentIndex(lines, 99999))
        assertEquals(-1, LrcParser.currentIndex(emptyList(), 100))
    }

    @Test
    fun cleansTitles() {
        assertEquals("Hey Jude", TrackNormalizer.cleanTitle("Hey Jude - Remastered 2015"))
        assertEquals("Song", TrackNormalizer.cleanTitle("Song (feat. Someone)"))
        assertEquals("Song", TrackNormalizer.cleanTitle("Song - Radio Edit"))
        assertEquals("Anti-Hero", TrackNormalizer.cleanTitle("Anti-Hero"))
        assertEquals("Mix Tape", TrackNormalizer.cleanTitle("Mix Tape"))
        assertEquals("A - B", TrackNormalizer.cleanTitle("A - B"))
    }

    @Test
    fun picksPrimaryArtist() {
        assertEquals("Drake", TrackNormalizer.primaryArtist("Drake, Rihanna"))
        assertEquals("Macklemore", TrackNormalizer.primaryArtist("Macklemore & Ryan Lewis"))
        assertEquals("AC/DC", TrackNormalizer.primaryArtist("AC/DC"))
        assertEquals("Zivert", TrackNormalizer.primaryArtist("Zivert feat. Someone"))
    }

    @Test
    fun matcherPrefersSyncedWithinTolerance() {
        val c = listOf(
            LyricsCandidate(1, 200.0, hasSynced = false, hasPlain = true, instrumental = false),
            LyricsCandidate(2, 202.0, hasSynced = true, hasPlain = true, instrumental = false),
            LyricsCandidate(3, 260.0, hasSynced = true, hasPlain = true, instrumental = false),
        )
        assertEquals(2L, LrclibMatcher.pickBest(c, 200.5)?.id)
    }

    @Test
    fun matcherRejectsWrongVersion() {
        val c = listOf(LyricsCandidate(3, 260.0, hasSynced = true, hasPlain = true, instrumental = false))
        assertNull(LrclibMatcher.pickBest(c, 200.0))
        assertEquals(3L, LrclibMatcher.pickBest(c, null)?.id)
    }

    @Test
    fun parsesEnhancedWordTags() {
        val lines = LrcParser.parse("[00:10.00]<00:10.00>Hello <00:10.50>big world")
        assertEquals(1, lines.size)
        assertEquals("Hello big world", lines[0].text)
        assertEquals(listOf(10000L, 10500L, 10500L), lines[0].words?.map { it.timeMs })
        assertEquals(listOf("Hello", "big", "world"), lines[0].words?.map { it.text })
    }

    @Test
    fun estimatesWordTimesWithinLine() {
        val line = LyricLine(1000, "aa bbbb cc")
        val words = WordTiming.words(line, nextLineMs = 3000)
        assertEquals(listOf("aa", "bbbb", "cc"), words.map { it.text })
        assertEquals(1000L, words[0].timeMs)
        // Increasing and finishing before the next line.
        assertEquals(true, words.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
        assertEquals(true, words.last().timeMs < 3000)
    }

    @Test
    fun longGapDoesNotStretchWords() {
        val line = LyricLine(0, "one two")
        val words = WordTiming.words(line, nextLineMs = 60_000)
        assertEquals(true, words.last().timeMs < 2_000)
    }

    @Test
    fun usesRealWordTimesWhenPresent() {
        val real = listOf(LyricWord(100, "a"), LyricWord(900, "b"))
        assertEquals(real, WordTiming.words(LyricLine(100, "a b", real), 5000))
    }

    @Test
    fun wordProgressFades() {
        val w = LyricWord(1000, "x")
        assertEquals(true, WordTiming.progress(w, 900) == 0f)
        assertEquals(true, WordTiming.progress(w, 2000) == 1f)
    }
}
