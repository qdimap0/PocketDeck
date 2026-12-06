package io.github.qdimap0.pocketdeck.media

import android.service.notification.NotificationListenerService

/**
 * We don't read notifications at all. Android only lets apps with an enabled
 * notification listener see other apps' media sessions (MediaSessionManager.getActiveSessions),
 * so this empty service is what grants access to "what Spotify is playing".
 */
class MediaListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        NowPlayingRepository.start(applicationContext)
    }
}
