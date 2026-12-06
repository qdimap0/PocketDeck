package io.github.qdimap0.pocketdeck.spotify

import android.content.Context
import android.content.SharedPreferences

/**
 * Spotify app settings. Every user registers their own app at
 * https://developer.spotify.com/dashboard (in development mode Spotify only lets in the users
 * added to that app) and types its Client ID in the settings. Not a secret: the login uses PKCE,
 * no client secret exists in the app.
 */
object SpotifyConfig {
    private var sp: SharedPreferences? = null

    fun init(context: Context) {
        if (sp == null) sp = context.applicationContext.getSharedPreferences("spotify_config", Context.MODE_PRIVATE)
    }

    /** The user's Client ID ("" = not set up yet). */
    val clientId: String get() = sp?.getString(K_CLIENT, null)?.trim().orEmpty()

    /** 32 hex characters, as the dashboard shows it. */
    fun isValidClientId(id: String) = Regex("[0-9a-fA-F]{32}").matches(id.trim())

    fun setClientId(id: String) {
        sp?.edit()?.putString(K_CLIENT, id.trim())?.apply()
    }

    const val PORT = 8888

    /** Must be added exactly like this in the Spotify dashboard (Redirect URIs). */
    const val REDIRECT_URI = "http://127.0.0.1:$PORT/callback"
    const val DASHBOARD_URL = "https://developer.spotify.com/dashboard"

    val SCOPES = listOf(
        "playlist-read-private",
        "playlist-read-collaborative",
        "user-library-read",
        "user-read-playback-state",
        "user-modify-playback-state",
    ).joinToString(" ")

    val isConfigured: Boolean get() = clientId.isNotBlank()

    private const val K_CLIENT = "client_id"
}
