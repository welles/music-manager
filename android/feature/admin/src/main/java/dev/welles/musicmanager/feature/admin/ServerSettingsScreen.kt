package dev.welles.musicmanager.feature.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.SettingsKeys
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The settings as edited, over a rotation: the object, what is typed but not (yet) valid, and whether it is saving. */
internal class SettingsEdits : ViewModel() {
    var settings by mutableStateOf<JsonObject?>(null)
    var saved by mutableStateOf<JsonObject?>(null)
    /** Typed text per field path, also when it is not a valid value (then it is not in [settings]). */
    val texts = mutableStateMapOf<String, String>()
    val errors = mutableStateMapOf<String, String>()
    var busy by mutableStateOf(false)
}

private data class Loaded(val settings: JsonObject, val keys: SettingsKeys)

/**
 * The server's settings ("Einstellungen"), as on the web page, section by section. Saved together with the button in
 * the bar; leaving with unsaved changes asks first. The web page's maintenance actions (covers, volume) are not here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSettingsScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onBack: () -> Unit,
) {
    val model = rememberLoad("server-settings") { Loaded(api.settings(), api.settingsKeys()) }
    val edits = viewModel<SettingsEdits>(key = "server-settings-edits")
    var open by rememberSaveable { mutableStateOf(listOf(settingSections.first().title)) }
    var leaving by remember { mutableStateOf(false) }
    val pending = edits.settings?.let { current -> edits.saved?.let { changes(it, current) } }
    val changed = (pending?.isNotEmpty() == true) || edits.errors.isNotEmpty()
    // Back on the page without changes: load again, the settings may have been changed elsewhere meanwhile.
    val unchanged by rememberUpdatedState(!changed)
    LifecycleResumeEffect(model) {
        if (unchanged) model.refresh()
        onPauseOrDispose {}
    }

    fun back() = if (changed) leaving = true else onBack()
    BackHandler(enabled = changed) { leaving = true }

    fun save() {
        val current = edits.settings ?: return
        val base = edits.saved ?: return
        if (edits.errors.isNotEmpty()) {
            scope.launch { snackbar.showSnackbar("Bitte erst die markierten Felder korrigieren.") }
            return
        }
        if (edits.busy) return
        edits.busy = true
        scope.launch {
            try {
                // Only what changed: the server puts it into what it has now.
                val stored = api.saveSettings(changes(base, current))
                edits.settings = stored
                edits.saved = stored
                edits.texts.clear()
                scope.launch { snackbar.showSnackbar("Einstellungen gespeichert") }
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                edits.busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Einstellungen") },
                    navigationIcon = { IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = { IconButton(onClick = ::save, enabled = changed && !edits.busy) { Icon(Icons.Default.Save, "Speichern") } },
                )
                if (edits.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { loaded ->
            // The loaded settings are the start; from then on the edited ones count.
            LaunchedEffect(loaded) {
                // The start, and a reload while nothing is changed.
                if (edits.settings == null || !changed) {
                    // Typed text that came to nothing must not hide the reloaded value.
                    edits.texts.clear()
                    edits.settings = loaded.settings
                    edits.saved = loaded.settings
                }
            }
            val settings = edits.settings ?: return@LoadContent
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(settingSections, key = { it.title }) { section ->
                    val expanded = section.title in open
                    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        Row(
                            Modifier.fillMaxWidth().clickable { open = if (expanded) open - section.title else open + section.title }.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        }
                        if (expanded) {
                            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                section.fields.forEach { field -> FieldRow(field, settings, loaded.keys, edits) }
                            }
                        }
                    }
                }
                item { Box(Modifier.padding(8.dp)) }
            }
        }
    }

    if (leaving) {
        Confirm("Nicht gespeichert", "Die Änderungen an den Einstellungen verwerfen?", "Verwerfen", { leaving = false }) {
            leaving = false
            edits.settings = edits.saved
            edits.texts.clear()
            edits.errors.clear()
            onBack()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FieldRow(field: SettingField, settings: JsonObject, keys: SettingsKeys, edits: SettingsEdits) {
    val missing = when (field.needs) {
        Needs.Anthropic -> !keys.anthropic
        Needs.LastFm -> !keys.lastFm
        Needs.Spotify -> !keys.spotify
        null -> false
    }
    fun set(value: kotlinx.serialization.json.JsonElement) {
        edits.settings = (edits.settings ?: return).with(field.path, value)
    }
    when (field) {
        is SettingField.Switch -> Row(
            Modifier.fillMaxWidth().clickable(enabled = !missing) { set(JsonPrimitive(!field.isOn(settings))) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(field.label, color = if (missing) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                if (missing) {
                    Text("Schlüssel auf dem Server fehlt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Switch(field.isOn(settings), { set(JsonPrimitive(it)) }, enabled = !missing)
        }
        is SettingField.Choice -> {
            var expanded by remember { mutableStateOf(false) }
            val current = field.value(settings)
            Box {
                OutlinedTextField(
                    field.options.firstOrNull { it.first == current }?.second ?: current.orEmpty(), {}, readOnly = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(field.label) }, supportingText = field.help?.let { { Text(it) } },
                    trailingIcon = { Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null) },
                )
                // Over the read-only field: a tap anywhere on it opens the choices.
                Box(Modifier.matchParentSize().clickable { expanded = true })
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    field.options.forEach { (value, label) ->
                        DropdownMenuItem({ Text(label) }, onClick = { set(JsonPrimitive(value)); expanded = false })
                    }
                }
            }
        }
        else -> {
            val text = edits.texts[field.path] ?: field.text(settings)
            val error = edits.errors[field.path]
            OutlinedTextField(
                text,
                { typed ->
                    edits.texts[field.path] = typed
                    field.parse(typed).fold(
                        onSuccess = { set(it); edits.errors.remove(field.path) },
                        onFailure = { edits.errors[field.path] = it.message ?: "Ungültig" },
                    )
                },
                Modifier.fillMaxWidth(),
                label = { Text(field.label) },
                supportingText = (error ?: field.help ?: if (field is SettingField.Items) "Kommagetrennt" else null)?.let { { Text(it) } },
                isError = error != null,
                singleLine = field !is SettingField.Lines,
                minLines = if (field is SettingField.Lines) 3 else 1,
                keyboardOptions = when (field) {
                    is SettingField.Whole -> KeyboardOptions(keyboardType = KeyboardType.Number)
                    is SettingField.Decimal -> KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    else -> KeyboardOptions.Default
                },
            )
        }
    }
}
