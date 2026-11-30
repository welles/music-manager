package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.MusicManagerApi
import okhttp3.OkHttpClient

/** What the playback service needs from the app (one API and HTTP client for everything). */
interface PlayerDependencies {
    val api: MusicManagerApi
    val httpClient: OkHttpClient
    val playerSettings: PlayerSettingsStore
}

/** Implemented by the app's [android.app.Application], where the service gets its dependencies. */
interface PlayerHost {
    val playerDependencies: PlayerDependencies
}
