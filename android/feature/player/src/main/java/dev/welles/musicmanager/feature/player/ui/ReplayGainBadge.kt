package dev.welles.musicmanager.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LabelOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.feature.player.ReplayGainStatus
import java.util.Locale

/**
 * A small chip with what ReplayGain does to the playing song: the icon says whether the song has a tag (equalizer),
 * has none (crossed-out tag: the value for untagged songs applies) or ReplayGain is off (greyed); the text is only
 * the change in dB. Tapped, it explains the values.
 */
@Composable
fun ReplayGainBadge(status: ReplayGainStatus, modifier: Modifier = Modifier) {
    var details by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val icon = when (status) {
        ReplayGainStatus.Off, is ReplayGainStatus.Tagged -> Icons.Default.GraphicEq
        is ReplayGainStatus.Untagged -> Icons.Default.LabelOff
    }
    val (label, color) = when (status) {
        ReplayGainStatus.Off -> null to colors.onSurfaceVariant.copy(alpha = 0.5f)
        is ReplayGainStatus.Untagged -> db(status.appliedDb) to colors.tertiary
        is ReplayGainStatus.Tagged -> db(status.appliedDb) to colors.primary
    }
    val description = when (status) {
        ReplayGainStatus.Off -> "ReplayGain aus"
        is ReplayGainStatus.Untagged -> "Kein ReplayGain-Tag"
        is ReplayGainStatus.Tagged -> if (status.limited) "ReplayGain, begrenzt" else "ReplayGain"
    }
    // Compact: the player's column does not scroll, so the badge takes no more room than a line of text.
    Row(
        modifier.clip(CircleShape).clickable(onClickLabel = "ReplayGain erklären") { details = true }
            .border(1.dp, colors.outlineVariant, CircleShape).padding(horizontal = if (label == null) 6.dp else 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, description, Modifier.size(16.dp), tint = color)
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = color)
    }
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
                            Text("Dafür gilt der Wert für Lieder ohne Tag aus den Einstellungen: ${db(status.untaggedDb)}.")
                            Preamp(status.preampDb)
                            Text("Angewendet: ${db(status.appliedDb)}")
                            Text(
                                "Unter Verwaltung → Wartung lässt sich die Lautstärke der Bibliothek messen.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        is ReplayGainStatus.Tagged -> {
                            Text("Tag: ${db(status.gainDb)}${status.peak?.let { ", Spitze ${"%.3f".format(Locale.GERMANY, it)}" }.orEmpty()}")
                            Preamp(status.preampDb)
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

@Composable
private fun Preamp(value: Double) {
    if (value != 0.0) Text("Vorverstärkung: ${db(value)}")
}

/** "−7,3 dB", "+1,5 dB", "0 dB"; "stumm" when nothing is left. */
internal fun db(value: Double): String = when {
    value.isNaN() || value.isInfinite() -> "stumm"
    kotlin.math.abs(value) < 0.05 -> "0 dB"
    else -> "%+.1f dB".format(Locale.GERMANY, value).replace('-', '−')
}
