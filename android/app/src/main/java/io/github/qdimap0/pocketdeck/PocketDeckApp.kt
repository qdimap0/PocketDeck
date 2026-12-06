package io.github.qdimap0.pocketdeck

import android.app.Application
import io.github.qdimap0.pocketdeck.desk.DeskNotifier
import io.github.qdimap0.pocketdeck.media.NowPlayingRepository
import io.github.qdimap0.pocketdeck.spotify.SpotifyAuth

class PocketDeckApp : Application() {
    override fun onCreate() {
        super.onCreate()
        L.init(this)
        NowPlayingRepository.start(this)
        SpotifyAuth.init(this)
        DeskNotifier.ensureChannel(this)
    }
}
