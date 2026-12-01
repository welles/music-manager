package dev.welles.musicmanager.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.feature.player.ReplayGainStatus
import java.util.Locale

/** A small chip with what ReplayGain does to the playing song; tapped, it explains the values. */
@Composable
fun ReplayGainBadge(status: ReplayGainStatus, modifier: Modifier = Modifier) {
    var details by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val (label, color) = when (status) {
        ReplayGainStatus.Off -> "ReplayGain aus" to colors.onSurfaceVariant
        is ReplayGainStatus.Untagged -> "Kein ReplayGain · ${db(status.appliedDb)}" to colors.tertiary
        is ReplayGainStatus.Tagged -> "ReplayGain ${db(status.appliedDb)}${if (status.limited) " (begrenzt)" else ""}" to colors.primary
    }
    AssistChip(
        onClick = { details = true },
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        leadingIcon = { Icon(Icons.Default.GraphicEq, null, Modifier.size(AssistChipDefaults.IconSize)) },
        colors = AssistChipDefaults.assistChipColors(labelColor = color, leadingIconContentColor = color),
        modifier = modifier,
    )
    if (details) {
        AlertDialog(
            onDismissRequest = { details = false },
            confirmButton = { TextButton(onClick = { details = false }) { Text("OK") } },
            title = { Text("ReplayGain") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (status) {
                        ReplayGainStatus.Off -> Text("ReplayGain ist in den Einstellungen ausgeschaltet: alle Lieder spielen in voller Lautstärke.")
                        is ReplayGainStatus.Untagged -> {
                            Text("Dieses Lied hat keinen ReplayGain-Tag.")
                            Text("Es wird um ${db(status.appliedDb)} geregelt, den Wert für Lieder ohne Tag aus den Einstellungen.")
                            Text(
                                "Unter Verwaltung → Wartung lässt sich die Lautstärke der Bibliothek messen.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        is ReplayGainStatus.Tagged -> {
                            Text("Tag: ${db(status.gainDb)}${status.peak?.let { ", Spitze ${"%.3f".format(Locale.GERMANY, it)}" }.orEmpty()}")
                            Text("Angewendet: ${db(status.appliedDb)}")
                            if (status.limited) {
                                Text(
                                    "Weniger als der Tag verlangt: lauter als die volle Lautstärke geht nicht, und die Spitze darf nicht übersteuern.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

private fun db(value: Double) =
    if (value.isInfinite()) "stumm" else "%+.1f dB".format(Locale.GERMANY, value).replace('-', '−')
