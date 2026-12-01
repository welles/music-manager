package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.MusicManagerApi
import okhttp3.OkHttpClient

/** What the playback service needs from the app (one API and HTTP client for everything). */
interface PlayerDependencies {
    val api: MusicManagerApi
    val httpClient: OkHttpClient
    val playerSettings: PlayerSettingsStore

    /** The songs kept on the phone; one per process (Media3's cache allows one instance per folder). */
    val offline: OfflineCache

    /** Favorites and reports, shared with the screens. */
    val songActions: SongActions

    /** One for the whole process: the reports of every run of the service go through it. */
    val playReporter: PlayReporter

    /** Waits until the saved server configuration is loaded (stream and cover URLs need it). */
    suspend fun awaitServer()
}

/** Implemented by the app's [android.app.Application], where the service gets its dependencies. */
interface PlayerHost {
    val playerDependencies: PlayerDependencies
}
