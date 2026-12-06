package io.github.qdimap0.pocketdeck.spotify

import io.github.qdimap0.pocketdeck.L

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.github.qdimap0.pocketdeck.desk.DeskActivity
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

sealed interface SpotifyAccount {
    data object NotConfigured : SpotifyAccount
    data object LoggedOut : SpotifyAccount
    data object Authorizing : SpotifyAccount
    data class LoggedIn(val userId: String, val displayName: String) : SpotifyAccount
    data class Failed(val message: String) : SpotifyAccount
}

/**
 * Spotify login with Authorization Code + PKCE (no client secret).
 *
 * The redirect goes to a loopback address (http://127.0.0.1:8888/callback): the app runs a tiny
 * HTTP listener on the phone for a few minutes to catch the code. Spotify officially allows
 * loopback redirects, unlike custom URL schemes which new apps often get rejected for.
 */
object SpotifyAuth {
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokenLock = Mutex()
    private var serverJob: Job? = null

    private val _account = MutableStateFlow<SpotifyAccount>(SpotifyAccount.NotConfigured)
    val account: StateFlow<SpotifyAccount> = _account.asStateFlow()

    private val prefs by lazy { appContext.getSharedPreferences("spotify", Context.MODE_PRIVATE) }

    fun init(context: Context) {
        SpotifyConfig.init(context)
        appContext = context.applicationContext
        _account.value = when {
            !SpotifyConfig.isConfigured -> SpotifyAccount.NotConfigured
            prefs.getString(K_REFRESH, null) != null -> SpotifyAccount.LoggedIn(
                prefs.getString(K_USER_ID, "") ?: "",
                prefs.getString(K_USER_NAME, "") ?: "",
            )
            else -> SpotifyAccount.LoggedOut
        }
    }

    // ------------------------------------------------------------------ login

    fun startLogin(context: Context) {
        if (!SpotifyConfig.isConfigured) return
        val verifier = randomString(64)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        val state = randomString(16)
        val url = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", SpotifyConfig.clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", SpotifyConfig.REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .appendQueryParameter("scope", SpotifyConfig.SCOPES)
            .build()

        _account.value = SpotifyAccount.Authorizing
        serverJob?.cancel()
        serverJob = scope.launch {
            val server = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), SpotifyConfig.PORT))
                    soTimeout = 5 * 60 * 1000
                }
            } catch (e: IOException) {
                _account.value = SpotifyAccount.Failed(L.tr("Не удалось открыть порт ${SpotifyConfig.PORT}: ${e.message}", "Couldn't open port ${SpotifyConfig.PORT}: ${e.message}"))
                return@launch
            }
            server.use {
                // The listener is ready: now send the user to Spotify's login page.
                withContext(Dispatchers.Main) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                waitForCallback(it, verifier, state)
            }
        }
    }

    private suspend fun waitForCallback(server: ServerSocket, verifier: String, expectedState: String) {
        while (true) {
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                _account.value = SpotifyAccount.LoggedOut
                return
            } catch (_: IOException) {
                return // cancelled
            }
            socket.use { s ->
                val requestLine = s.getInputStream().bufferedReader().readLine() ?: return@use
                val path = requestLine.split(" ").getOrNull(1).orEmpty()
                if (!path.startsWith("/callback")) {
                    respond(s, 404, "Not found") // e.g. /favicon.ico
                    return@use
                }
                val uri = Uri.parse("http://127.0.0.1$path")
                val code = uri.getQueryParameter("code")
                val error = uri.getQueryParameter("error")
                if (error != null || code == null || uri.getQueryParameter("state") != expectedState) {
                    respond(s, 200, page(L.tr("Вход отменён", "Login cancelled"), L.tr("Можно закрыть эту вкладку и вернуться в PocketDeck.", "You can close this tab and return to PocketDeck.")))
                    _account.value = SpotifyAccount.LoggedOut
                    return
                }
                respond(s, 200, page(L.tr("Готово!", "Done!"), L.tr("Spotify подключён. Возвращайся в PocketDeck.", "Spotify is connected. Head back to PocketDeck.")))
                try {
                    exchangeCode(code, verifier)
                } catch (e: Exception) {
                    _account.value = SpotifyAccount.Failed(L.tr("Ошибка входа: ${e.message}", "Login error: ${e.message}"))
                    return
                }
                bringAppToFront()
                return
            }
        }
    }

    private fun respond(s: Socket, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        s.getOutputStream().apply {
            write(head.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun page(title: String, text: String) = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>PocketDeck</title>
        <style>
          body{background:#0b0b0f;color:#fff;font-family:sans-serif;display:flex;flex-direction:column;
               align-items:center;justify-content:center;height:90vh;text-align:center;margin:0 24px}
          h1{font-size:32px;margin:0 0 12px} p{color:#b3b3bd;font-size:18px}
          a{margin-top:24px;background:#1ed760;color:#000;padding:16px 28px;border-radius:999px;
            text-decoration:none;font-weight:700;font-size:18px}
        </style></head><body>
        <h1>$title</h1><p>$text</p><a href="pocketdeck://auth-done">${L.tr("Вернуться в PocketDeck", "Back to PocketDeck")}</a>
        </body></html>
    """.trimIndent()

    private fun bringAppToFront() {
        try {
            appContext.startActivity(
                Intent(appContext, DeskActivity::class.java)
                    .setData(Uri.parse("pocketdeck://auth-done"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (_: Exception) {
            // Background start blocked: the page's button brings the user back.
        }
    }

    // ------------------------------------------------------------------ tokens

    private fun exchangeCode(code: String, verifier: String) {
        val json = postForm(
            mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to SpotifyConfig.REDIRECT_URI,
                "client_id" to SpotifyConfig.clientId,
                "code_verifier" to verifier,
            )
        )
        saveTokens(json)
        val me = SpotifyApi.meBlocking(json.getString("access_token"))
        prefs.edit().putString(K_USER_ID, me.first).putString(K_USER_NAME, me.second).apply()
        _account.value = SpotifyAccount.LoggedIn(me.first, me.second)
    }

    /** A valid access token, refreshed if needed; null when logged out. */
    suspend fun accessToken(forceRefresh: Boolean = false): String? = tokenLock.withLock {
        withContext(Dispatchers.IO) {
            val refresh = prefs.getString(K_REFRESH, null) ?: return@withContext null
            val access = prefs.getString(K_ACCESS, null)
            val expiresAt = prefs.getLong(K_EXPIRES, 0L)
            if (!forceRefresh && access != null && System.currentTimeMillis() < expiresAt - 60_000) {
                return@withContext access
            }
            val json = try {
                postForm(
                    mapOf(
                        "grant_type" to "refresh_token",
                        "refresh_token" to refresh,
                        "client_id" to SpotifyConfig.clientId,
                    )
                )
            } catch (e: SpotifyHttpException) {
                if (e.code == 400 || e.code == 401) logout() // refresh token revoked
                throw e
            }
            saveTokens(json)
            json.getString("access_token")
        }
    }

    private fun saveTokens(json: JSONObject) {
        val editor = prefs.edit()
            .putString(K_ACCESS, json.getString("access_token"))
            .putLong(K_EXPIRES, System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
        // Spotify may or may not rotate the refresh token.
        json.optString("refresh_token").takeIf { it.isNotBlank() && it != "null" }?.let {
            editor.putString(K_REFRESH, it)
        }
        editor.apply()
    }

    private fun postForm(params: Map<String, String>): JSONObject {
        val body = params.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val conn = URL("https://accounts.spotify.com/api/token").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw SpotifyHttpException(code, text)
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /** New Client ID from the settings: tokens of another Spotify app are useless, log out. */
    fun setClientId(id: String) {
        SpotifyConfig.setClientId(id)
        logout()
    }

    fun logout() {
        prefs.edit().clear().apply()
        _account.value = if (SpotifyConfig.isConfigured) SpotifyAccount.LoggedOut else SpotifyAccount.NotConfigured
    }

    private fun randomString(length: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = SecureRandom()
        return (1..length).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }

    private const val K_ACCESS = "access_token"
    private const val K_REFRESH = "refresh_token"
    private const val K_EXPIRES = "expires_at"
    private const val K_USER_ID = "user_id"
    private const val K_USER_NAME = "user_name"
}

class SpotifyHttpException(val code: Int, body: String) : IOException("HTTP $code ${body.take(200)}")
