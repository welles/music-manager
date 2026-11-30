package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ReportItem
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The "Meldungen" page: open reports and the last done ones. Each one can be played, given a note, marked done (or
 * opened again), deleted, or its song moved to the trash, as on the web page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    onPlay: (Song) -> Unit,
    /** The report of a song was settled or opened again: the flag in the player follows. */
    onReportedChanged: (songId: String, reported: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val model = rememberLoad("reports") { api.reports() }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    /** Runs a change on the server, then shows the list as it is now; an error goes to the snackbar. */
    fun change(done: String? = null, action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
                model.refresh()
                done?.let { snackbar.showSnackbar(it) }
            } catch (e: ApiException) {
                snackbar.showSnackbar(e.message ?: "Fehler")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Meldungen") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { reports ->
            val open = reports.filter { it.resolvedAt == null }
            val done = reports.filter { it.resolvedAt != null }
            Column(Modifier.fillMaxSize()) {
                PrimaryTabRow(selectedTabIndex = tab) {
                    Tab(tab == 0, { tab = 0 }, text = { Text(if (open.isEmpty()) "Offen" else "Offen (${open.size})") })
                    Tab(tab == 1, { tab = 1 }, text = { Text("Erledigt") })
                }
                PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                    val shown = if (tab == 0) open else done
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shown.isEmpty()) {
                            item {
                                Text(
                                    if (tab == 0) "Keine offenen Meldungen." else "Noch nichts erledigt.",
                                    Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(shown, key = { it.id }) { report ->
                            ReportCard(
                                report, api, scope,
                                onPlay = onPlay,
                                onSaveNote = { note -> api.updateReport(report.id, note = note) },
                                onResolve = { resolved ->
                                    change(if (resolved) "Erledigt" else "Wieder geöffnet") {
                                        api.updateReport(report.id, resolved = resolved)
                                        onReportedChanged(report.songId, !resolved)
                                    }
                                },
                                onDelete = {
                                    change("Meldung gelöscht") {
                                        api.deleteReport(report.id)
                                        if (report.resolvedAt == null) onReportedChanged(report.songId, false)
                                    }
                                },
                                onTrash = { song ->
                                    change {
                                        val result = api.trashSongs(listOf(song.id))
                                        if (result.moved == 0) throw ApiException(result.errors.firstOrNull() ?: "Nicht in den Papierkorb verschoben")
                                        // The song is gone: that settles the report, as on the web page.
                                        if (report.resolvedAt == null) api.updateReport(report.id, resolved = true)
                                        onReportedChanged(report.songId, false)
                                        snackbar.showSnackbar("„${song.title}“ ist im Papierkorb")
                                    }
                                },
                            )
                        }
                        item { Spacer(Modifier.size(16.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportCard(
    report: ReportItem,
    api: MusicManagerApi,
    scope: CoroutineScope,
    onPlay: (Song) -> Unit,
    onSaveNote: suspend (String) -> Unit,
    onResolve: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onTrash: (Song) -> Unit,
) {
    val song = report.song
    var note by rememberSaveable(report.id) { mutableStateOf(report.note.orEmpty()) }
    var saved by remember(report.id) { mutableStateOf(report.note.orEmpty()) }
    var confirm by remember { mutableStateOf<String?>(null) }

    // The note is saved a moment after typing stops, like on the web page.
    LaunchedEffect(note) {
        if (note == saved) return@LaunchedEffect
        delay(NOTE_DELAY_MS)
        runCatching { onSaveNote(note) }.onSuccess { saved = note }
    }

    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(api.coverUrlOrNull(song?.coverId, 120), Modifier.size(48.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(song?.title ?: report.title ?: report.songId, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (song != null) listOfNotNull(song.artist, song.album).joinToString(" · ") else "${report.artist ?: ""} · nicht mehr in der Bibliothek",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (song != null) IconButton(onClick = { onPlay(song) }) { Icon(Icons.Default.PlayArrow, "Abspielen") }
            }
            Text(
                buildString {
                    append("Gemeldet ${formatTime(report.reportedAt)}")
                    if (report.count > 1) append(" · ${report.count}× gemeldet, zuletzt ${formatTime(report.lastReportedAt)}")
                    report.resolvedAt?.let { append(" · erledigt ${formatTime(it)}") }
                },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                note, { if (it.length <= MAX_NOTE) note = it }, Modifier.fillMaxWidth(),
                placeholder = { Text("Notiz (z. B. falsche Version, Aussetzer bei 2:10)") }, minLines = 1,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (song != null) {
                    OutlinedButton(onClick = { confirm = "trash" }) {
                        Icon(Icons.Default.DeleteOutline, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Papierkorb", Modifier.padding(start = 6.dp))
                    }
                }
                if (report.resolvedAt == null) {
                    Button(onClick = { scope.launch { if (note != saved) runCatching { onSaveNote(note) }; onResolve(true) } }) {
                        Icon(Icons.Default.Check, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Erledigt", Modifier.padding(start = 6.dp))
                    }
                } else {
                    OutlinedButton(onClick = { onResolve(false) }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Wieder öffnen", Modifier.padding(start = 6.dp))
                    }
                }
                IconButton(onClick = { confirm = "delete" }) { Icon(Icons.Default.Delete, "Meldung löschen") }
            }
        }
    }

    val name = song?.title ?: report.title ?: report.songId
    when (confirm) {
        "delete" -> Confirm("Meldung löschen", "Die Meldung zu „$name“ löschen?", "Löschen", { confirm = null }) { confirm = null; onDelete() }
        "trash" -> Confirm(
            "In den Papierkorb", "„$name“ aus der Bibliothek in den Papierkorb verschieben? Die Meldung gilt dann als erledigt.", "Verschieben",
            { confirm = null },
        ) { confirm = null; song?.let(onTrash) }
    }
}

@Composable
internal fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

private const val NOTE_DELAY_MS = 800L
private const val MAX_NOTE = 2000
