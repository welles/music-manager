package dev.welles.musicmanager.feature.update

import androidx.compose.animation.animateContentSize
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.AppRelease
import kotlinx.coroutines.launch

/**
 * A card while an update is there: what it brings and a button to install it, then its progress, or what went wrong.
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
            val canInstall = updater.canInstall()
            Banner(modifier, Icons.Default.SystemUpdate, "Update verfügbar", details(s.release)) {
                Changes(updater.changesSinceInstalled(s.release))
                if (!canInstall) {
                    Text(
                        "Android muss der App einmal erlauben, Apps zu installieren.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    if (dismissible) TextButton(onClick = { updater.dismiss(s.release) }) { Text("Später") }
                    Button(onClick = {
                        if (!canInstall) context.startActivity(updater.installPermissionIntent()) else updater.downloadAndInstall(s.release)
                    }) {
                        Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                        Text(if (canInstall) "Installieren" else "Erlauben", Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
        is UpdateState.Downloading -> Banner(modifier, Icons.Default.Download, "Update wird geladen", "${(s.progress * 100).toInt()} % von ${megabytes(s.release.size)}") {
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
        }
        is UpdateState.Installing -> Banner(modifier, Icons.Default.SystemUpdate, "Update wird installiert", "Die App startet danach neu.") {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is UpdateState.NeedsConfirmation -> Banner(modifier, Icons.Default.CheckCircle, "Update bereit", details(s.release)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = { updater.confirm(s) }) { Text("Jetzt installieren") }
            }
        }
        is UpdateState.Failed -> Banner(modifier, Icons.Default.ErrorOutline, "Update fehlgeschlagen", s.message, error = true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { scope.launch { updater.check() } }) { Text("Erneut prüfen") }
            }
        }
    }
}

private fun details(release: AppRelease) = "Version ${release.versionCode} (${release.versionName}) · ${megabytes(release.size)}"

private fun megabytes(bytes: Long) = "%.1f MB".format(bytes / 1_048_576.0)

/** The new things, the first few at once and the rest on demand. */
@Composable
private fun Changes(changes: List<dev.welles.musicmanager.core.api.AppChange>) {
    if (changes.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = if (all) changes else changes.take(FIRST)
    Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Neu", style = MaterialTheme.typography.labelLarge)
        shown.forEach { Text("• ${it.text}", style = MaterialTheme.typography.bodySmall) }
        if (changes.size > FIRST) {
            TextButton(onClick = { all = !all }) { Text(if (all) "Weniger anzeigen" else "${changes.size - FIRST} weitere anzeigen") }
        }
    }
}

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

private const val FIRST = 3
