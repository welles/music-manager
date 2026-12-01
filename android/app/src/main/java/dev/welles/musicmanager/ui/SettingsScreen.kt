package dev.welles.musicmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.AppContainer
import dev.welles.musicmanager.BuildConfig
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.ServerInfo
import dev.welles.musicmanager.feature.player.ui.PlayerSettingsSection
import dev.welles.musicmanager.feature.update.UpdateBanner

/** Player settings, the server the app talks to, and the versions (with the update, if there is one). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onOpenSetup: () -> Unit, onBack: () -> Unit) {
    val config by container.config.collectAsStateWithLifecycle()
    var info by remember { mutableStateOf<ServerInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(config) {
        if (config?.isComplete != true) return@LaunchedEffect
        try {
            info = container.api.info()
            error = null
            container.updater.check()
        } catch (e: ApiException) {
            error = e.message
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Einstellungen") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Wiedergabe", style = MaterialTheme.typography.titleMedium)
            PlayerSettingsSection(container.playerSettings)
            HorizontalDivider()
            Text("Server", style = MaterialTheme.typography.titleMedium)
            Text(config?.url.orEmpty())
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                info != null -> Text("Server ${info!!.serverVersion} · API ${info!!.apiVersion}", style = MaterialTheme.typography.bodyMedium)
                else -> Text("Verbinde …", style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedButton(onClick = onOpenSetup) { Text("Server ändern") }
            HorizontalDivider()
            Text("App", style = MaterialTheme.typography.titleMedium)
            Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodyMedium)
            UpdateBanner(container.updater, dismissible = false)
        }
    }
}
