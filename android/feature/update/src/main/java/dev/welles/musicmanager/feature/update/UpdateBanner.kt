package dev.welles.musicmanager.feature.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.AppRelease
import kotlinx.coroutines.launch

/**
 * A card while an update is there: version, size and a button to install it, then its progress, or what went wrong.
 * Nothing otherwise. With [dismissible] the offer can be put off ("Später") until a newer version comes.
 */
@Composable
fun UpdateBanner(updater: Updater, modifier: Modifier = Modifier, dismissible: Boolean = true) {
    val state by updater.state.collectAsStateWithLifecycle()
    val dismissed by updater.dismissed.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    when (val s = state) {
        UpdateState.Idle -> Unit
        is UpdateState.Available -> if (!dismissible || dismissed < s.release.versionCode) {
            // Read again when coming back from the system page that allows installing.
            var canInstall by remember { mutableStateOf(updater.canInstall()) }
            LifecycleResumeEffect(Unit) {
                canInstall = updater.canInstall()
                onPauseOrDispose {}
            }
            Banner(modifier, Icons.Default.SystemUpdate, "Update verfügbar", details(s.release)) {
                if (!canInstall) {
                    Text(
                        "Android muss der App einmal erlauben, Apps zu installieren.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (dismissible) TextButton(onClick = { updater.dismiss(s.release) }) { Text("Später") }
                    Button(onClick = {
                        if (!updater.canInstall()) context.startActivity(updater.installPermissionIntent()) else updater.downloadAndInstall(s.release)
                    }) {
                        Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                        Text(if (canInstall) "Installieren" else "Erlauben", Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
        is UpdateState.Downloading -> Banner(modifier, Icons.Default.Download, "Update wird geladen", "${(s.progress * 100).toInt()} % von ${megabytes(s.release.size)}") {
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth(), trackColor = track())
        }
        is UpdateState.Installing -> Banner(modifier, Icons.Default.SystemUpdate, "Update wird installiert", "Die App wird dabei beendet.") {
            LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = track())
        }
        is UpdateState.NeedsConfirmation -> Banner(modifier, Icons.Default.CheckCircle, "Update bereit", details(s.release)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = { updater.confirm(s) }) { Text("Jetzt installieren") }
            }
        }
        is UpdateState.Failed -> Banner(modifier, Icons.Default.ErrorOutline, "Update fehlgeschlagen", s.message, error = true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = { scope.launch { updater.check() } },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) { Text("Erneut prüfen") }
            }
        }
    }
}

private fun details(release: AppRelease) = "Version ${release.versionName} (${release.versionCode}) · ${megabytes(release.size)}"

@Composable
private fun track() = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)

private fun megabytes(bytes: Long) = "%.1f MB".format(bytes / 1_048_576.0)

@Composable
private fun Banner(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String,
    error: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val container = if (error) colors.errorContainer else colors.primaryContainer
    val onContainer = if (error) colors.onErrorContainer else colors.onPrimaryContainer
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(40.dp).background(if (error) colors.error else colors.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = if (error) colors.onError else colors.onPrimary)
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall)
                }
            }
            content()
        }
    }
}
