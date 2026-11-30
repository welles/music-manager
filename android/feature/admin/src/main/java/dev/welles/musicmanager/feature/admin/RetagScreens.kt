package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.EditForm
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.RetagPreview
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The edited form over a rotation, and what the shared fields were when loaded (to know what was changed). */
internal class EditEdits : ViewModel() {
    var form by mutableStateOf<EditForm?>(null)
    var initial by mutableStateOf<EditForm?>(null)
    var busy by mutableStateOf(false)
}

/**
 * "Tags bearbeiten", as on the web page: the shared fields for all files, number, title and artists per file. The
 * changes go into a preview first (with the own rules), written only after confirming there. Edited files count as
 * tagged by hand and are no longer overwritten from MusicBrainz when retagging.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryEditScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    songIds: List<String>,
    /** Files by their library entry (those without a song ID), besides [songIds]. */
    entryIds: List<Int> = emptyList(),
    onBack: () -> Unit,
    /** The preview is computed: on to its page. */
    onPreview: () -> Unit,
) {
    val key = "edit-${songIds.joinToString(",")}-${entryIds.joinToString(",")}"
    val model = rememberLoad(key) { api.editForm(songIds, entryIds) }
    val edits = viewModel<EditEdits>(key = "$key-edits")

    fun preview() {
        val form = edits.form ?: return
        val initial = edits.initial ?: return
        if (edits.busy) return
        edits.busy = true
        // A shared field goes along when it was changed, or when all files had the same value (then it is set again).
        fun shared(value: String?, before: String?) = value.takeIf { it != before || before != null }
        scope.launch {
            try {
                api.previewEdit(
                    form.rows, shared(form.album, initial.album), shared(form.albumArtists, initial.albumArtists),
                    shared(form.date, initial.date), shared(form.genres, initial.genres),
                )
                onPreview()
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
                    title = { Text("Tags bearbeiten") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = { IconButton(onClick = ::preview, enabled = !edits.busy && edits.form?.rows?.isNotEmpty() == true) { Icon(Icons.Default.Preview, "Vorschau") } },
                )
                if (edits.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { loaded ->
            LaunchedEffect(loaded) {
                if (edits.form == null) {
                    edits.form = loaded
                    edits.initial = loaded
                }
            }
            val form = edits.form ?: return@LoadContent
            val mixed = form.rows.size > 1
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(
                        "Änderungen gehen erst in eine Vorschau (mit den eigenen Regeln), geschrieben wird nach Bestätigung. Mehrere Werte mit „;“ " +
                            "trennen. Bearbeitete Dateien gelten danach als manuell getaggt.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (form.missing.isNotEmpty()) {
                    item {
                        Text("${form.missing.size} Datei(en) nicht mehr vorhanden, werden übersprungen.", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (form.rows.isEmpty()) {
                    item { Text("Keine der ausgewählten Dateien ist mehr vorhanden.") }
                } else {
                    item {
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Gemeinsam für alle ${form.rows.size} Datei(en)", style = MaterialTheme.typography.titleSmall)
                                SharedField("Album", form.album, edits.initial?.album, mixed) { edits.form = form.copy(album = it) }
                                SharedField("Album-Künstler", form.albumArtists, edits.initial?.albumArtists, mixed) { edits.form = form.copy(albumArtists = it) }
                                SharedField("Datum", form.date, edits.initial?.date, mixed) { edits.form = form.copy(date = it) }
                                SharedField("Genres", form.genres, edits.initial?.genres, mixed) { edits.form = form.copy(genres = it) }
                                if (mixed) {
                                    Text("Leere Felder mit „verschiedene“ bleiben je Datei unverändert.", style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    items(form.rows.size, key = { form.rows[it].entryId }) { i ->
                        val row = form.rows[i]
                        fun change(changed: dev.welles.musicmanager.core.api.EditRow) {
                            edits.form = form.copy(rows = form.rows.toMutableList().also { it[i] = changed })
                        }
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row.relativePath, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        row.track?.toString().orEmpty(),
                                        { t -> if (t.isEmpty() || t.all(Char::isDigit) && t.length <= 3) change(row.copy(track = t.toIntOrNull())) },
                                        Modifier.width(76.dp), label = { Text("Nr.") }, singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    )
                                    OutlinedTextField(row.title.orEmpty(), { change(row.copy(title = it)) }, Modifier.weight(1f), label = { Text("Titel") }, singleLine = true)
                                }
                                OutlinedTextField(row.artists, { change(row.copy(artists = it)) }, Modifier.fillMaxWidth(), label = { Text("Künstler") }, singleLine = true)
                            }
                        }
                    }
                    item {
                        Button(onClick = ::preview, enabled = !edits.busy, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Preview, null, Modifier.size(ButtonDefaults.IconSize))
                            Text("Vorschau", Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

/** A field for all files; empty with "verschiedene" while the files differ and nothing was typed. */
@Composable
private fun SharedField(label: String, value: String?, initial: String?, mixed: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value.orEmpty(), onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        placeholder = if (mixed && initial == null && value == null) ({ Text("verschiedene") }) else null,
    )
}

/**
 * "Neu taggen": the retag job's progress, then its preview, file by file what changes; the chosen changes are written.
 * The job is shared with the web page (one at a time).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RetagScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onBack: () -> Unit,
) {
    val model = rememberLoad("retag") { api.retagState() }
    val state by model.state.collectAsStateWithLifecycle()
    val job = (state as? Load.Done)?.value
    var deselected by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    var movePaths by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // While the job runs (preview or writing), its progress is followed while the page is seen.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(job?.running) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while ((model.state.value as? Load.Done)?.value?.running == true) {
                delay(POLL_MS)
                model.refresh()
            }
        }
    }
    // A new preview (here or elsewhere): what was unticked belongs to the old one. (Kept over a rotation.)
    var deselectedFor by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(job?.generation) {
        val generation = job?.generation ?: return@LaunchedEffect
        if (deselectedFor != generation) {
            deselected = emptyList()
            deselectedFor = generation
        }
    }
    val open = job?.previews.orEmpty().filter { it.changed && !it.applied }
    val chosen = open.filter { it.entryId !in deselected }

    fun apply() {
        if (busy || chosen.isEmpty()) return
        busy = true
        scope.launch {
            try {
                api.applyRetag(chosen.map { it.entryId }, movePaths, job!!.generation)
                scope.launch { snackbar.showSnackbar("${chosen.size} Datei(en) werden geschrieben") }
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                busy = false
                model.refresh()
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Neu taggen") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = {
                        IconButton(onClick = ::apply, enabled = !busy && job?.running == false && chosen.isNotEmpty()) {
                            Icon(Icons.Default.Save, "Übernehmen")
                        }
                    },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { j ->
            if (j.running) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${j.phase ?: "Läuft"} … ${j.progress} von ${j.total}")
                    LinearProgressIndicator(progress = { if (j.total > 0) j.progress / j.total.toFloat() else 0f }, modifier = Modifier.fillMaxWidth())
                }
                return@LoadContent
            }
            val applied = j.previews.count { it.applied }
            val unchanged = j.previews.count { !it.changed && it.error == null && !it.applied }
            val errors = j.previews.count { it.error != null }
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            listOf("${open.size} geändert", "$unchanged unverändert", "$applied geschrieben", "$errors Fehler").joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (j.previews.isEmpty()) Text("Keine Vorschau – erst Dateien bearbeiten oder neu taggen.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val discardable = j.previews.filter { it.canDiscardOutsideEdits && !it.applied }
                        if (discardable.isNotEmpty()) {
                            val discarding = discardable.any { it.discardsOutsideEdits }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Externe Änderungen verwerfen (neu aus MusicBrainz, ${discardable.size} Datei(en))", Modifier.weight(1f))
                                Switch(discarding, { on ->
                                    if (busy) return@Switch
                                    busy = true
                                    scope.launch {
                                        try {
                                            api.previewRetagFiles(j.previews.filter { !it.applied }.map { it.entryId }, on)
                                        } catch (e: ApiException) {
                                            scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
                                        } finally {
                                            busy = false
                                            model.refresh()
                                        }
                                    }
                                }, enabled = !busy)
                            }
                        }
                        if (open.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().clickable { movePaths = !movePaths }, verticalAlignment = Alignment.CenterVertically) {
                                Text("Dateien bei geändertem Pfad verschieben", Modifier.weight(1f))
                                Switch(movePaths, { movePaths = it })
                            }
                            Button(onClick = ::apply, enabled = !busy && chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Save, null, Modifier.size(ButtonDefaults.IconSize))
                                Text("Übernehmen (${chosen.size})", Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
                items(j.previews.filter { it.changed || it.error != null }, key = { it.entryId }) { p ->
                    PreviewCard(p, selected = p.entryId !in deselected) { on ->
                        deselected = if (on) deselected - p.entryId else deselected + p.entryId
                    }
                }
            }
        }
    }
}

/** One file of the preview: what changes in its tags and path; a checkbox while it is not written yet. */
@Composable
private fun PreviewCard(p: RetagPreview, selected: Boolean, onSelect: (Boolean) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (p.changed && !p.applied && p.error == null) Checkbox(selected, onSelect)
                Text(p.relativePath, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
            }
            when {
                p.error != null -> Text(p.error!!, color = MaterialTheme.colorScheme.error)
                p.applied -> Text("Geschrieben", color = MaterialTheme.colorScheme.primary)
            }
            p.method?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (p.editedOutside) {
                Text(
                    if (p.discardsOutsideEdits) "Externe Änderungen werden verworfen" else "Extern geändert – die Änderungen bleiben",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                )
            }
            tagChanges(p).forEach { (name, before, after) ->
                Column {
                    Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(before.ifEmpty { "–" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(after.ifEmpty { "–" }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                }
            }
            // Once written, the path may have stayed (moving was off): only an open change shows where it would go.
            if (p.pathChanged && !p.applied) {
                Text("Neuer Pfad", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(p.newRelativePath.orEmpty(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

/** The tags whose values differ, by name (case-insensitive, as the server compares them): name, before, after. */
internal fun tagChanges(p: RetagPreview): List<Triple<String, String, String>> {
    val names = (p.before.map { it.name } + p.after.map { it.name }).distinctBy { it.lowercase() }
    return names.mapNotNull { name ->
        val before = p.before.firstOrNull { it.name.equals(name, ignoreCase = true) }?.values.orEmpty()
        val after = p.after.firstOrNull { it.name.equals(name, ignoreCase = true) }?.values.orEmpty()
        if (before == after) null else Triple(name, before.joinToString("; "), after.joinToString("; "))
    }
}

private const val POLL_MS = 1_000L
