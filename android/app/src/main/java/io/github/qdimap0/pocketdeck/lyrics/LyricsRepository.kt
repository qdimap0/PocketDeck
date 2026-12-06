package io.github.qdimap0.pocketdeck.lyrics

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.qdimap0.pocketdeck.media.TrackInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/**
 * Fetches lyrics from lrclib.net (free, no API key) and caches them on disk,
 * so songs you've already heard work without mobile internet.
 */
class LyricsRepository(context: Context) {

    private val cacheDir = File(context.filesDir, "lyrics").apply { mkdirs() }

    private val memory = object : LinkedHashMap<String, Lyrics>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lyrics>?) = size > 64
    }

    suspend fun get(track: TrackInfo, force: Boolean = false): Lyrics = withContext(Dispatchers.IO) {
        val key = track.key
        if (!force) {
            synchronized(memory) { memory[key] }?.let { return@withContext it }
            readDisk(key)?.let { cached ->
                synchronized(memory) { memory[key] = cached }
                return@withContext cached
            }
        }

        val result = try {
            fetch(track)
        } catch (e: IOException) {
            return@withContext Lyrics.Error(e.message ?: "network error")
        }

        synchronized(memory) { memory[key] = result }
        // "Not found" stays in memory only: lrclib grows, the song may appear later.
        if (result !is Lyrics.NotFound) writeDisk(key, result)
        result
    }

    fun clearCache() {
        synchronized(memory) { memory.clear() }
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    // ---------------------------------------------------------------- network

    private fun fetch(track: TrackInfo): Lyrics {
        val durationSec = track.durationMs.takeIf { it > 0 }?.let { it / 1000.0 }
        val title = TrackNormalizer.cleanTitle(track.title)
        val artist = TrackNormalizer.primaryArtist(track.artist)

        // 1) Exact lookup by metadata (fast, cached on lrclib's side).
        val exactParams = buildList {
            add("track_name" to track.title)
            add("artist_name" to track.artist)
            if (track.album.isNotBlank()) add("album_name" to track.album)
            if (durationSec != null) add("duration" to durationSec.toLong().toString())
        }
        val (code, body) = httpGet("$BASE/get?${query(exactParams)}")
        if (code == 200 && body != null) {
            val lyrics = toLyrics(JSONObject(body))
            if (lyrics != null) return lyrics
        }

        // 2) Search with a cleaned title + first artist, pick the best duration match.
        search(listOf("track_name" to title, "artist_name" to artist), durationSec)?.let { return it }

        // 3) Free-text search as a last resort.
        search(listOf("q" to "$artist $title"), durationSec)?.let { return it }

        return Lyrics.NotFound
    }

    private fun search(params: List<Pair<String, String>>, durationSec: Double?): Lyrics? {
        val (code, body) = httpGet("$BASE/search?${query(params)}")
        if (code != 200 || body == null) return null
        val arr = JSONArray(body)
        val objects = (0 until arr.length()).map { arr.getJSONObject(it) }
        val candidates = objects.map {
            LyricsCandidate(
                id = it.optLong("id"),
                durationSec = it.optDouble("duration", 0.0),
                hasSynced = it.str("syncedLyrics") != null,
                hasPlain = it.str("plainLyrics") != null,
                instrumental = it.optBoolean("instrumental", false),
            )
        }
        val best = LrclibMatcher.pickBest(candidates, durationSec) ?: return null
        return toLyrics(objects[candidates.indexOf(best)])
    }

    private fun toLyrics(obj: JSONObject): Lyrics? {
        obj.str("syncedLyrics")?.let { lrc ->
            val lines = LrcParser.parse(lrc)
            if (lines.isNotEmpty()) return Lyrics.Synced(lines)
        }
        obj.str("plainLyrics")?.let { return Lyrics.Plain(it.lines()) }
        if (obj.optBoolean("instrumental", false)) return Lyrics.Instrumental
        return null
    }

    private fun httpGet(url: String): Pair<Int, String?> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 12_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        try {
            val code = conn.responseCode
            val body = if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun query(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    // ---------------------------------------------------------------- disk cache

    private fun fileFor(key: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
            .joinToString("") { String.format(Locale.US, "%02x", it) }
        return File(cacheDir, "$hash.json")
    }

    private fun readDisk(key: String): Lyrics? = try {
        val f = fileFor(key)
        if (!f.exists()) null else {
            val obj = JSONObject(f.readText())
            when (obj.optString("type")) {
                "synced" -> Lyrics.Synced(LrcParser.parse(obj.getString("lrc")))
                "plain" -> Lyrics.Plain(obj.getString("text").lines())
                "instrumental" -> Lyrics.Instrumental
                else -> null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun writeDisk(key: String, lyrics: Lyrics) {
        val obj = JSONObject()
        when (lyrics) {
            is Lyrics.Synced -> {
                obj.put("type", "synced")
                obj.put("lrc", lyrics.lines.joinToString("\n") { line ->
                    val body = line.words?.joinToString(" ") { w -> "<${formatTime(w.timeMs)}>${w.text}" } ?: line.text
                    "[${formatTime(line.timeMs)}]$body"
                })
            }
            is Lyrics.Plain -> {
                obj.put("type", "plain")
                obj.put("text", lyrics.lines.joinToString("\n"))
            }
            Lyrics.Instrumental -> obj.put("type", "instrumental")
            else -> return
        }
        try {
            fileFor(key).writeText(obj.toString())
        } catch (_: IOException) {
            // Cache is best-effort.
        }
    }

    private fun formatTime(ms: Long): String {
        val min = ms / 60_000
        val sec = (ms % 60_000) / 1000
        val cs = (ms % 1000) / 10
        return String.format(Locale.US, "%02d:%02d.%02d", min, sec, cs)
    }

    private companion object {
        const val BASE = "https://lrclib.net/api"
        const val USER_AGENT = "PocketDeck/1.0 (Android desk panel)"
    }
}

/** org.json returns the string "null" for JSON null; treat it (and blanks) as absent. */
private fun JSONObject.str(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
