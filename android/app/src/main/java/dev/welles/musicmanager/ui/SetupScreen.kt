package dev.welles.musicmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.AppContainer
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.AuthInterceptor
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ServerConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Server address, app key and Cloudflare Access service token. "Verbinden" checks them against the server before
 * they are saved, so a typo shows right here and not later as an empty library.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(container: AppContainer, onDone: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var clientId by rememberSaveable { mutableStateOf("") }
    var clientSecret by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (loaded) return@LaunchedEffect
        container.configStore.config.first()?.let {
            url = it.url
            apiKey = it.apiKey
            clientId = it.accessClientId
            clientSecret = it.accessClientSecret
        }
        loaded = true
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Server einrichten") }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Server-Adresse") },
                placeholder = { Text("https://music.example.com") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                apiKey, { apiKey = it }, Modifier.fillMaxWidth(), label = { Text("App-API-Schlüssel") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                supportingText = { Text("MusicManager__AppApiKey des Servers") },
            )
            Text("Cloudflare Access (optional)", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(clientId, { clientId = it }, Modifier.fillMaxWidth(), label = { Text("Client-ID des Service-Tokens") }, singleLine = true)
            OutlinedTextField(
                clientSecret, { clientSecret = it }, Modifier.fillMaxWidth(), label = { Text("Client-Secret des Service-Tokens") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = !checking && url.isNotBlank() && apiKey.isNotBlank(),
                    onClick = {
                        val config = ServerConfig(url, apiKey, clientId, clientSecret)
                        if (config.baseUrl == null) {
                            error = "Keine gültige Adresse (mit https:// angeben)"
                            return@Button
                        }
                        checking = true
                        error = null
                        scope.launch {
                            try {
                                // Checked with the new values before they replace the saved ones.
                                val client = container.httpClient.newBuilder().apply {
                                    interceptors().clear()
                                    addInterceptor(AuthInterceptor({ config }, "Music Manager Android"))
                                }.build()
                                MusicManagerApi(client) { config }.info()
                                container.configStore.save(config)
                                onDone()
                            } catch (e: ApiException) {
                                error = e.message
                            } finally {
                                checking = false
                            }
                        }
                    },
                ) { Text("Verbinden") }
                if (checking) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
    }
}
