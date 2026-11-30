package dev.welles.musicmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import dev.welles.musicmanager.feature.update.UpdateBanner

/** For now: which server the app talks to and which versions run. The library follows with the player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(container: AppContainer, onOpenSetup: () -> Unit) {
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
                title = { Text("Music Manager") },
                actions = { IconButton(onClick = onOpenSetup) { Icon(Icons.Default.Settings, "Server einrichten") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UpdateBanner(container.updater)
            Text(config?.url.orEmpty(), style = MaterialTheme.typography.titleMedium)
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                info != null -> Text("Server ${info!!.serverVersion} · API ${info!!.apiVersion}")
                else -> Text("Verbinde …")
            }
            Text("App ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall)
        }
    }
}
