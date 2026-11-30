package dev.welles.musicmanager.feature.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** A small card while an update is there: offer, progress, or what went wrong. Nothing otherwise. */
@Composable
fun UpdateBanner(updater: Updater, modifier: Modifier = Modifier) {
    val state by updater.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    when (val s = state) {
        UpdateState.Idle -> Unit
        is UpdateState.Available -> Banner(modifier, "Neue Version ${s.release.versionName} verfügbar (${s.release.size / 1024 / 1024} MB)") {
            TextButton(onClick = {
                if (!updater.canInstall()) context.startActivity(updater.installPermissionIntent())
                else updater.downloadAndInstall(s.release)
            }) { Text(if (updater.canInstall()) "Installieren" else "Installation erlauben") }
        }
        is UpdateState.Downloading -> Banner(modifier, "Lade Version ${s.release.versionName} …") {
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
        }
        is UpdateState.Installing -> Banner(modifier, "Installiere Version ${s.release.versionName} …") {}
        is UpdateState.NeedsConfirmation -> Banner(modifier, "Version ${s.release.versionName} ist bereit") {
            TextButton(onClick = { updater.confirm(s) }) { Text("Installation bestätigen") }
        }
        is UpdateState.Failed -> Banner(modifier, "Update fehlgeschlagen: ${s.message}") {
            TextButton(onClick = { scope.launch { updater.check() } }) { Text("Erneut prüfen") }
        }
    }
}

@Composable
private fun Banner(modifier: Modifier, text: String, action: @Composable () -> Unit) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
            action()
        }
    }
}
