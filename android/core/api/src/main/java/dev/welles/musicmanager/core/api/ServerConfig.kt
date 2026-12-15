package dev.welles.musicmanager.core.api

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where Music Manager is and how to get through: its address (e.g. `https://music.example.com`), the app API key
 * and, behind Cloudflare Access, the service token's ID and secret.
 */
data class ServerConfig(
    val url: String,
    val apiKey: String,
    val accessClientId: String = "",
    val accessClientSecret: String = "",
) {
    /** The address as a URL, or null when it is not a valid http(s) address. */
    val baseUrl: HttpUrl? get() = url.trim().trimEnd('/').toHttpUrlOrNull()

    val isComplete: Boolean get() = baseUrl != null && apiKey.isNotBlank()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * The setup JSON from the web app's QR code or clipboard (Einstellungen › Android-App):
         * `{"url": …, "apiKey": …, "clientId": …, "clientSecret": …}`. Null when it is not that.
         */
        fun parseSetupJson(text: String): ServerConfig? = runCatching { json.decodeFromString<SetupJson>(text.trim()) }
            .getOrNull()
            ?.let { ServerConfig(it.url, it.apiKey, it.clientId, it.clientSecret) }
            ?.takeIf { it.isComplete }
    }
}

@Serializable
private class SetupJson(val url: String, val apiKey: String, val clientId: String = "", val clientSecret: String = "")

private val Context.serverStore by preferencesDataStore("server")

/** Keeps the [ServerConfig] in the app's private storage. */
class ServerConfigStore(private val context: Context) {
    private object Keys {
        val Url = stringPreferencesKey("url")
        val ApiKey = stringPreferencesKey("api_key")
        val AccessClientId = stringPreferencesKey("access_client_id")
        val AccessClientSecret = stringPreferencesKey("access_client_secret")
    }

    /** The saved configuration, or null before the first setup. */
    val config: Flow<ServerConfig?> = context.serverStore.data.map { p ->
        val url = p[Keys.Url] ?: return@map null
        ServerConfig(url, p[Keys.ApiKey].orEmpty(), p[Keys.AccessClientId].orEmpty(), p[Keys.AccessClientSecret].orEmpty())
    }

    suspend fun save(config: ServerConfig) {
        context.serverStore.edit { p ->
            p[Keys.Url] = config.url.trim().trimEnd('/')
            p[Keys.ApiKey] = config.apiKey.trim()
            p[Keys.AccessClientId] = config.accessClientId.trim()
            p[Keys.AccessClientSecret] = config.accessClientSecret.trim()
        }
    }
}
