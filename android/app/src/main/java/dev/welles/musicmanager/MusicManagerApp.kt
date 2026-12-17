package dev.welles.musicmanager

import android.app.Application
import androidx.media3.cast.Cast
import androidx.media3.cast.CastParams
import androidx.media3.common.util.UnstableApi
import dev.welles.musicmanager.core.api.AuthInterceptor
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ServerConfig
import dev.welles.musicmanager.core.api.ServerConfigStore
import dev.welles.musicmanager.feature.player.OfflineCache
import dev.welles.musicmanager.feature.player.PlayerConnection
import dev.welles.musicmanager.feature.player.PlayerDependencies
import dev.welles.musicmanager.feature.player.PlayerHost
import dev.welles.musicmanager.feature.player.PlayerSettingsStore
import dev.welles.musicmanager.feature.player.PlayReporter
import dev.welles.musicmanager.feature.player.SongActions
import java.io.File
import kotlinx.coroutines.flow.first
import dev.welles.musicmanager.feature.update.Updater
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient

/** Everything the screens and the player share, created once (no DI framework needed for one app). */
class AppContainer(app: Application) : PlayerDependencies {
    val scope = CoroutineScope(SupervisorJob())
    val configStore = ServerConfigStore(app)

    /** The saved configuration; null until it is loaded or set up. */
    val config: StateFlow<ServerConfig?> = configStore.config.stateIn(scope, SharingStarted.Eagerly, null)

    /** One client for API, streams and covers: same keys, same connection pool. */
    override val httpClient: OkHttpClient = AuthInterceptor.configure(OkHttpClient.Builder(), { config.value }, "Music Manager Android")
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override val api = MusicManagerApi(httpClient) { config.value }

    override val playerSettings = PlayerSettingsStore(app)

    override val offline by lazy { OfflineCache(app) }

    /**
     * Images: the server's with the app's client (keys, no redirects); others (Cover Art Archive, which redirects to
     * archive.org, and the CDNs of Spotify and Deezer) with a plain client that follows redirects and sends no keys.
     */
    val imageCalls: okhttp3.Call.Factory by lazy {
        val plain = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        okhttp3.Call.Factory { request ->
            if (request.url.host == config.value?.baseUrl?.host) httpClient.newCall(request) else plain.newCall(request)
        }
    }

    override val playReporter = PlayReporter(File(app.filesDir, "pending-plays.json"), api, scope)

    override suspend fun awaitServer() {
        // Nothing set up yet: nothing to wait for (the URLs then fail, as they must).
        if (configStore.config.first() == null) return
        config.first { it != null }
    }

    override val songActions = SongActions(api)

    /** The screens' connection to the playback service (connected while the app is visible). */
    val player = PlayerConnection(app, api, songActions, offline)

    val updater = Updater(app, scope, api, httpClient, BuildConfig.VERSION_CODE, enabled = !BuildConfig.DEBUG && BuildConfig.SELF_UPDATE).also(Updater::register)
}

class MusicManagerApp : Application(), PlayerHost, SingletonImageLoader.Factory {
    /**
     * Made on first use, from whichever thread: the cover provider may be asked (by Android Auto, on a binder thread)
     * while the app's own start is still running.
     */
    val container: AppContainer by lazy { AppContainer(this) }

    override val playerDependencies: PlayerDependencies get() = container

    /**
     * Covers come through the app's client, with the keys and the Cloudflare token; those kept with offline songs from
     * the phone ([OfflineCoverInterceptor]).
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OfflineCoverInterceptor { container.offline })
            add(OkHttpNetworkFetcherFactory(callFactory = { container.imageCalls }))
        }
        .crossfade(true)
        .build()

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        container // made now, so the saved server is loaded early
        // Cast (speakers with Chromecast built in) with Google's default receiver; the Cast button and the playback
        // service need it started. Without Google Play services it fails quietly and the button stays hidden.
        // Cast.initialize uses Media3's own options (no OPTIONS_PROVIDER_CLASS_NAME in the manifest needed).
        runCatching { Cast.getSingletonInstance(this).initialize(CastParams.DEFAULT) }
            .onFailure { android.util.Log.w("MusicManagerApp", "Cast not available", it) }
    }
}
