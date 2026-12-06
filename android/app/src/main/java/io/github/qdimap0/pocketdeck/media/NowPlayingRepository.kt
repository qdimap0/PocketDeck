package io.github.qdimap0.pocketdeck.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Follows the active media session (Spotify first) and exposes the current track,
 * playback position and transport controls.
 */
object NowPlayingRepository {
    const val SPOTIFY_PACKAGE = "com.spotify.music"

    private val _track = MutableStateFlow<TrackInfo?>(null)
    val track: StateFlow<TrackInfo?> = _track.asStateFlow()

    private val _playback = MutableStateFlow<PlaybackInfo?>(null)
    val playback: StateFlow<PlaybackInfo?> = _playback.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private var listenerComponent: ComponentName? = null
    private var controller: MediaController? = null
    private var listening = false

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list.orEmpty()) }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishMetadata(controller)

        override fun onPlaybackStateChanged(state: PlaybackState?) = publishState(state)

        override fun onSessionDestroyed() {
            controller?.unregisterCallback(this)
            controller = null
            rescan()
        }
    }

    /** True when the user has enabled our notification listener in system settings. */
    fun hasPermission(context: Context): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver, "enabled_notification_listeners"
        ) ?: return false
        val ours = ComponentName(context, MediaListenerService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == ours }
    }

    /** Safe to call repeatedly (app start, activity resume, listener connected). */
    fun start(context: Context) {
        val ctx = context.applicationContext
        if (!hasPermission(ctx)) return
        val m = ctx.getSystemService(MediaSessionManager::class.java) ?: return
        val component = ComponentName(ctx, MediaListenerService::class.java)
        manager = m
        listenerComponent = component
        try {
            if (!listening) {
                m.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
                listening = true
            }
            pick(m.getActiveSessions(component))
        } catch (_: SecurityException) {
            // Permission was revoked or the listener isn't bound yet.
            listening = false
        }
    }

    private fun rescan() {
        val m = manager ?: return
        val c = listenerComponent ?: return
        try {
            pick(m.getActiveSessions(c))
        } catch (_: SecurityException) {
            pick(emptyList())
        }
    }

    private fun pick(sessions: List<MediaController>) {
        val best = sessions.firstOrNull { it.packageName == SPOTIFY_PACKAGE }
            ?: sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull()

        val current = controller
        if (current != null && best != null && current.sessionToken == best.sessionToken) {
            // Same session: just make sure the state is fresh.
            publishMetadata(current)
            publishState(current.playbackState)
            return
        }
        current?.unregisterCallback(callback)
        controller = best
        best?.registerCallback(callback, handler)
        publishMetadata(best)
        publishState(best?.playbackState)
    }

    private fun publishMetadata(c: MediaController?) {
        val md = c?.metadata
        if (md == null) {
            _track.value = null
            return
        }
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        if (title.isBlank()) {
            _track.value = null
            return
        }
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        val fresh = TrackInfo(
            title = title,
            artist = artist,
            album = md.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "",
            durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION),
            art = art,
            packageName = c.packageName,
        )
        val old = _track.value
        // Spotify often sends the cover in a second update; don't flash an empty cover meanwhile.
        _track.value = if (old != null && old.key == fresh.key && fresh.art == null) {
            fresh.copy(art = old.art)
        } else {
            fresh
        }
    }

    private fun publishState(s: PlaybackState?) {
        if (s == null) {
            _playback.value = null
            return
        }
        val updateTime = s.lastPositionUpdateTime.takeIf { it > 0 } ?: SystemClock.elapsedRealtime()
        _playback.value = PlaybackInfo(
            isPlaying = s.state == PlaybackState.STATE_PLAYING,
            positionMs = s.position.coerceAtLeast(0L),
            updateTimeMs = updateTime,
            speed = if (s.playbackSpeed == 0f) 1f else s.playbackSpeed,
        )
    }

    val hasSession: Boolean get() = controller != null

    fun playPause() {
        val c = controller ?: return
        if (_playback.value?.isPlaying == true) c.transportControls.pause()
        else c.transportControls.play()
    }

    fun next() {
        controller?.transportControls?.skipToNext()
    }

    fun previous() {
        controller?.transportControls?.skipToPrevious()
    }

    fun seekTo(positionMs: Long) {
        controller?.transportControls?.seekTo(positionMs.coerceAtLeast(0L))
    }

    /**
     * Fallback when Spotify isn't connected through its Web API: some players expose
     * shuffle/repeat as custom media-session actions. Returns false if there is none.
     */
    fun sendCustomAction(keyword: String): Boolean {
        val c = controller ?: return false
        val action = c.playbackState?.customActions?.firstOrNull {
            it.action.contains(keyword, ignoreCase = true) || it.name.toString().contains(keyword, ignoreCase = true)
        } ?: return false
        c.transportControls.sendCustomAction(action.action, null)
        return true
    }

    /**
     * Sends a "play" media key to the system: resumes the last player (Spotify)
     * even when it has no active session, without opening its UI.
     */
    fun resumeLastPlayer(context: Context) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
    }

    fun openSpotify(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(SPOTIFY_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }
}
