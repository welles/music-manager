package dev.welles.musicmanager.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.feature.player.PlayerSettings
import dev.welles.musicmanager.feature.player.PlayerSettingsStore
import dev.welles.musicmanager.feature.player.ReplayGainMode
import dev.welles.musicmanager.feature.player.StreamQuality
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** ReplayGain and stream quality, for the settings screen. */
@Composable
fun PlayerSettingsSection(store: PlayerSettingsStore) {
    val settings by store.settings.collectAsState(initial = null)
    val current = settings ?: return
    val scope = rememberCoroutineScope()
    fun save(changed: PlayerSettings) = scope.launch { store.save(changed) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("ReplayGain", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReplayGainMode.entries.forEach { mode ->
                FilterChip(current.replayGain == mode, { save(current.copy(replayGain = mode)) }, label = { Text(mode.label) })
            }
        }
        if (current.replayGain != ReplayGainMode.Off) {
            DbSlider("Vorverstärkung", current.preampDb, -12f..0f) { save(current.copy(preampDb = it)) }
            DbSlider("Titel ohne ReplayGain", current.untaggedDb, -15f..0f) { save(current.copy(untaggedDb = it)) }
        }
        Text("Qualität über mobile Daten", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StreamQuality.entries.forEach { quality ->
                FilterChip(current.mobileQuality == quality, { save(current.copy(mobileQuality = quality)) }, label = { Text(quality.label) })
            }
        }
        Text("Im WLAN wird die Originaldatei abgespielt; auf dem Handy gespeicherte Lieder in ihrer Qualität, bis sie im WLAN " +
            "neu vorgeladen werden.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Offline", style = MaterialTheme.typography.titleSmall)
        StepSlider("Nächste Lieder vorladen", current.preloadCount.toFloat(), 0f..20f, { "${it.roundToInt()}" }) {
            save(current.copy(preloadCount = it.roundToInt()))
        }
        StepSlider("Speicher für Offline-Lieder", current.offlineLimitGb, 1f..32f, { "${it.roundToInt()} GB" }) {
            save(current.copy(offlineLimitGb = it))
        }
        Text(
            "Gespielte und vorgeladene Lieder bleiben auf dem Handy, bis der Speicher voll ist; dann gehen die am längsten " +
                "nicht gehörten zuerst.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StepSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String, onChange: (Float) -> Unit,
) {
    var dragging by remember(value) { mutableStateOf(value) }
    Text("$label: ${format(dragging)}", style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = dragging,
        onValueChange = { dragging = it.roundToInt().toFloat() },
        onValueChangeFinished = { onChange(dragging) },
        valueRange = range,
        steps = (range.endInclusive - range.start).toInt() - 1,
    )
}

@Composable
private fun DbSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    var dragging by remember(value) { mutableStateOf(value) }
    Text("$label: ${"%+.0f".format(dragging)} dB", style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = dragging,
        onValueChange = { dragging = it.roundToInt().toFloat() },
        onValueChangeFinished = { onChange(dragging) },
        valueRange = range,
        steps = (range.endInclusive - range.start).toInt() - 1,
    )
}
