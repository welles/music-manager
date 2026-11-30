package dev.welles.musicmanager

import android.app.Application
import dev.welles.musicmanager.core.api.AuthInterceptor
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ServerConfig
import dev.welles.musicmanager.core.api.ServerConfigStore
import dev.welles.musicmanager.feature.update.Updater
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient

/** Everything the screens and the player share, created once (no DI framework needed for one app). */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob())
    val configStore = ServerConfigStore(app)

    /** The saved configuration; null until it is loaded or set up. */
    val config: StateFlow<ServerConfig?> = configStore.config.stateIn(scope, SharingStarted.Eagerly, null)

    /** One client for API, streams and covers: same keys, same connection pool. */
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(AuthInterceptor({ config.value }, "Music Manager Android ${BuildConfig.VERSION_NAME}"))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val api = MusicManagerApi(httpClient) { config.value }

    val updater = Updater(app, api, httpClient, BuildConfig.VERSION_CODE, enabled = !BuildConfig.DEBUG).also(Updater::register)
}

class MusicManagerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
