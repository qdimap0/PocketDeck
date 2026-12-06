package io.github.qdimap0.pocketdeck.spotify

import io.github.qdimap0.pocketdeck.L

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import io.github.qdimap0.pocketdeck.media.NowPlayingRepository
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class SpotifyPlaylist(
    val name: String,
    val uri: String,
    val imageUrl: String?,
    val subtitle: String,
    val isLikedSongs: Boolean = false,
)

/** Playback on any Spotify Connect device, as GET /me/player reports it. */
data class RemotePlayback(
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val imageUrl: String?,
    val isPlaying: Boolean,
    val progressMs: Long,
    val deviceName: String?,
)

/** Shuffle and repeat as Spotify reports them. repeat: "off", "context" (playlist) or "track". */
data class PlayerModes(val shuffle: Boolean, val repeat: String)

/** The few Spotify Web API calls the car screen needs. */
object SpotifyApi {
    private const val BASE = "https://api.spotify.com/v1"

    /** Liked Songs first, then the user's playlists (own + followed). */
    suspend fun playlists(): List<SpotifyPlaylist> = withContext(Dispatchers.IO) {
        val account = SpotifyAuth.account.value as? SpotifyAccount.LoggedIn
        val result = mutableListOf<SpotifyPlaylist>()
        if (account != null && account.userId.isNotBlank()) {
            result += SpotifyPlaylist(
                name = L.tr("Любимые треки", "Liked Songs"),
                uri = "spotify:user:${account.userId}:collection",
                imageUrl = null,
                subtitle = L.tr("Твоя медиатека", "Your library"),
                isLikedSongs = true,
            )
        }

        var url: String? = "$BASE/me/playlists?limit=50"
        var firstPage = true
        while (url != null) {
            val (code, body) = call("GET", url)
            if (firstPage && code == 400) {
                // Page size limits were cut in 2026 for some endpoints; fall back to a smaller page.
                url = "$BASE/me/playlists?limit=20"
                firstPage = false
                continue
            }
            firstPage = false
            if (code !in 200..299 || body == null) throw SpotifyHttpException(code, body.orEmpty())
            val page = JSONObject(body)
            val items = page.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val p = items.optJSONObject(i) ?: continue
                val uri = p.optString("uri").takeIf { it.startsWith("spotify:") } ?: continue
                val owner = p.optJSONObject("owner")?.optString("display_name").orEmpty()
                // Field was renamed from "tracks" to "items" in 2026; support both.
                val total = (p.optJSONObject("items") ?: p.optJSONObject("tracks"))?.optInt("total", -1) ?: -1
                result += SpotifyPlaylist(
                    name = p.optString("name").ifBlank { L.tr("Без названия", "Untitled") },
                    uri = uri,
                    imageUrl = bestImage(p.optJSONArray("images")),
                    subtitle = listOfNotNull(
                        owner.takeIf { it.isNotBlank() && it != "null" },
                        total.takeIf { it >= 0 }?.let { L.tr("$it треков", "$it tracks") },
                    ).joinToString(" · "),
                )
            }
            url = page.optString("next").takeIf { it.startsWith("http") }
        }
        result
    }

    /**
     * Starts [contextUri] (playlist or Liked Songs) on this phone's Spotify.
     * Returns null on success, otherwise a message for the user.
     */
    suspend fun play(context: Context, contextUri: String): String? = withContext(Dispatchers.IO) {
        var deviceId = phoneDeviceId()
        if (deviceId == null) {
            // Spotify is idle and not visible as a device: wake it up, then look again.
            withContext(Dispatchers.Main) { NowPlayingRepository.resumeLastPlayer(context) }
            for (attempt in 1..5) {
                delay(1_500)
                deviceId = phoneDeviceId()
                if (deviceId != null) break
            }
        }
        val id = deviceId ?: return@withContext L.tr("Spotify на телефоне не отвечает. Открой Spotify и включи любой трек.", "Spotify on the phone isn't responding. Open Spotify and play any track.")

        val body = JSONObject().put("context_uri", contextUri).toString()
        val (code, _) = call("PUT", "$BASE/me/player/play?device_id=$id", body)
        when (code) {
            in 200..299 -> null
            403 -> L.tr("Spotify не разрешил запуск (нужен Premium у владельца приложения)", "Spotify refused to start playback (the app owner needs Premium)")
            404 -> L.tr("Spotify на телефоне не найден. Открой Spotify и попробуй ещё раз.", "Spotify not found on the phone. Open Spotify and try again.")
            else -> L.tr("Не удалось запустить (код $code)", "Couldn't start playback (code $code)")
        }
    }

    /** Current shuffle/repeat, or null when nothing is playing on any device. */
    suspend fun playerModes(): PlayerModes? = withContext(Dispatchers.IO) {
        val (code, body) = call("GET", "$BASE/me/player")
        if (code != 200 || body.isNullOrBlank()) return@withContext null
        val json = JSONObject(body)
        PlayerModes(json.optBoolean("shuffle_state"), json.optString("repeat_state", "off"))
    }

    suspend fun setShuffle(on: Boolean): Boolean = withContext(Dispatchers.IO) {
        val device = phoneDeviceId()?.let { "&device_id=$it" }.orEmpty()
        call("PUT", "$BASE/me/player/shuffle?state=$on$device").first in 200..299
    }

    /** [mode]: "off", "context" or "track". */
    suspend fun setRepeat(mode: String): Boolean = withContext(Dispatchers.IO) {
        val device = phoneDeviceId()?.let { "&device_id=$it" }.orEmpty()
        call("PUT", "$BASE/me/player/repeat?state=$mode$device").first in 200..299
    }

    /**
     * What Spotify is playing on any of the user's devices (the desk screen shows the PC's playback).
     * Uses GET /me/player, covered by the existing user-read-playback-state scope.
     * Returns null when nothing is playing or the item isn't a track.
     */
    suspend fun currentPlayback(): RemotePlayback? = withContext(Dispatchers.IO) {
        val (code, body) = call("GET", "$BASE/me/player?additional_types=track")
        if (code == 204 || (code in 200..299 && body.isNullOrBlank())) return@withContext null
        if (code !in 200..299 || body == null) throw SpotifyHttpException(code, body.orEmpty())
        val json = JSONObject(body)
        val item = json.optJSONObject("item") ?: return@withContext null
        if (item.optString("type", "track") != "track") return@withContext null
        val artists = item.optJSONArray("artists")
        val artist = (0 until (artists?.length() ?: 0))
            .mapNotNull { artists?.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
            .joinToString(", ")
        val album = item.optJSONObject("album")
        RemotePlayback(
            title = item.optString("name"),
            artist = artist,
            album = album?.optString("name").orEmpty(),
            durationMs = item.optLong("duration_ms"),
            imageUrl = album?.optJSONArray("images")?.optJSONObject(0)?.optString("url")?.takeIf { it.startsWith("http") },
            isPlaying = json.optBoolean("is_playing"),
            progressMs = json.optLong("progress_ms"),
            deviceName = json.optJSONObject("device")?.optString("name")?.takeIf { it.isNotBlank() && it != "null" },
        )
    }

    /** Seeks whatever device is playing (desk screen: tap on a lyric line). */
    suspend fun seek(positionMs: Long): Boolean = withContext(Dispatchers.IO) {
        call("PUT", "$BASE/me/player/seek?position_ms=${positionMs.coerceAtLeast(0)}").first in 200..299
    }

    /** Only this phone: never hijack playback on a PC or speaker. */
    private suspend fun phoneDeviceId(): String? {
        val (code, body) = call("GET", "$BASE/me/player/devices")
        if (code !in 200..299 || body == null) return null
        val devices = JSONObject(body).optJSONArray("devices") ?: return null
        val phones = (0 until devices.length())
            .mapNotNull { devices.optJSONObject(it) }
            .filter { it.optString("type").equals("Smartphone", ignoreCase = true) && !it.optBoolean("is_restricted") }
        val chosen = phones.firstOrNull { it.optBoolean("is_active") } ?: phones.firstOrNull()
        return chosen?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
    }

    /** Used right after login, before tokens are wired into [call]. */
    fun meBlocking(accessToken: String): Pair<String, String> {
        val (code, body) = http("GET", "$BASE/me", accessToken, null)
        if (code !in 200..299 || body == null) throw SpotifyHttpException(code, body.orEmpty())
        val json = JSONObject(body)
        val id = json.optString("id")
        val name = json.optString("display_name").takeIf { it.isNotBlank() && it != "null" } ?: id
        return id to name
    }

    private suspend fun call(method: String, url: String, body: String? = null): Pair<Int, String?> {
        val token = SpotifyAuth.accessToken() ?: throw SpotifyHttpException(401, "not logged in")
        val first = http(method, url, token, body)
        if (first.first != 401) return first
        val fresh = SpotifyAuth.accessToken(forceRefresh = true) ?: return first
        return http(method, url, fresh, body)
    }

    private fun http(method: String, url: String, token: String, body: String?): Pair<Int, String?> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            } else if (method == "PUT" || method == "POST") {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun bestImage(images: JSONArray?): String? {
        if (images == null || images.length() == 0) return null
        // Images come largest first; pick the one closest to ~300 px for the grid.
        val list = (0 until images.length()).mapNotNull { images.optJSONObject(it) }
        val sized = list.filter { it.optInt("width", 0) > 0 }
        val pick = sized.minByOrNull { kotlin.math.abs(it.optInt("width") - 300) } ?: list.first()
        return pick.optString("url").takeIf { it.startsWith("http") }
    }
}
