package dev.welles.musicmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.AppContainer
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.AuthInterceptor
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ServerConfig
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Server address, app key and Cloudflare Access service token: scanned from the web app's QR code (Einstellungen ›
 * Android-App), pasted as its JSON, or typed in. "Verbinden" checks them against the server before they are saved,
 * so a typo shows right here and not later as an empty library.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(container: AppContainer, onDone: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var clientId by rememberSaveable { mutableStateOf("") }
    var clientSecret by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    // While the scanner or the clipboard is read: no second scan, paste or connection check meanwhile.
    var reading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current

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

    fun connect(config: ServerConfig) {
        if (config.baseUrl == null) {
            error = "Keine gültige Adresse (mit https:// angeben)"
            return
        }
        checking = true
        error = null
        scope.launch {
            try {
                // Checked with the new values before they replace the saved ones.
                val client = AuthInterceptor.configure(
                    container.httpClient.newBuilder().apply { interceptors().clear() },
                    { config }, "Music Manager Android",
                ).build()
                MusicManagerApi(client) { config }.info()
                container.configStore.save(config)
                onDone()
            } catch (e: ApiException) {
                error = e.message
            } finally {
                checking = false
            }
        }
    }

    /** Takes a setup from the QR code or the clipboard into the fields and connects with it. */
    fun useSetup(text: String?, source: String) {
        val config = text?.let(ServerConfig::parseSetupJson)
        if (config == null) {
            error = "$source enthält keinen Zugang zu Music Manager"
            return
        }
        url = config.url
        apiKey = config.apiKey
        clientId = config.accessClientId
        clientSecret = config.accessClientSecret
        connect(config)
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Server einrichten") }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Web-App › Einstellungen › Android-App › Gerät: den QR-Code scannen, oder dort „Kopieren“ und hier „Einfügen“.",
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(enabled = !checking && !reading, onClick = {
                    error = null
                    reading = true
                    scope.launch {
                        val text = try {
                            scanQrCode(context)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = "QR-Scanner: ${e.message ?: e.javaClass.simpleName}"
                            null
                        } finally {
                            reading = false
                        }
                        if (text != null) useSetup(text, "Der QR-Code")
                    }
                }) {
                    Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(ButtonDefaults.IconSize))
                    Text("QR-Code scannen", Modifier.padding(start = 8.dp))
                }
                OutlinedButton(enabled = !checking && !reading, onClick = {
                    error = null
                    reading = true
                    scope.launch {
                        val text = try {
                            clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(context)?.toString()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = "Zwischenablage: ${e.message ?: e.javaClass.simpleName}"
                            return@launch
                        } finally {
                            reading = false
                        }
                        useSetup(text, "Die Zwischenablage")
                    }
                }) {
                    Icon(Icons.Outlined.ContentPaste, null, Modifier.size(ButtonDefaults.IconSize))
                    Text("Einfügen", Modifier.padding(start = 8.dp))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("Manuell", style = MaterialTheme.typography.titleSmall)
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
                    enabled = !checking && !reading && url.isNotBlank() && apiKey.isNotBlank(),
                    onClick = { connect(ServerConfig(url, apiKey, clientId, clientSecret)) },
                ) { Text("Verbinden") }
                if (checking) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
    }
}
