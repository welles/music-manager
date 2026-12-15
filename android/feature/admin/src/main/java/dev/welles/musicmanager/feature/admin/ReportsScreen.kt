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
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FavoriteBorder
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ReportItem
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.welles.musicmanager.feature.library.Load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Keeps the note edits across a rotation of the page. */
private class NotesModel(val edits: NoteEdits) : ViewModel()

/**
 * The "Meldungen" page: open reports and the last done ones. Each one can be played, given a note, marked done (or
 * opened again), deleted, or its song moved to the trash, as on the web page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    /** Lives with the app's main screen: changes go on when this page is left. */
    scope: CoroutineScope,
    /** Lives with the app: note saves go on when the page and the activity go (rotation). */
    appScope: CoroutineScope,
    onPlay: (Song) -> Unit,
    /** The report of a song was settled or opened again: the flag in the player follows. */
    onReportedChanged: (songId: String, reported: Boolean) -> Unit,
    /** Edits the song's tags ("Bearbeiten"). */
    onEdit: (songId: String) -> Unit,
    /** Retags the song with the current rules ("Neu taggen"). */
    onRetag: (songId: String) -> Unit,
    onBack: () -> Unit,
) {
    val model = rememberLoad("reports") { api.reports() }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    val notes = viewModel { NotesModel(NoteEdits(api, appScope, onError = {})) }.edits
    // The model outlives a rotation; its errors go to whichever page shows now.
    SideEffect { notes.onError = { message -> scope.launch { snackbar.showSnackbar(message) } } }
    // Leaving the page (and on rotation, which is harmless): save what was typed, against the notes loaded last.
    val lastNotes by rememberUpdatedState((model.state.collectAsStateWithLifecycle().value as? Load.Done)?.value.orEmpty().associate { it.id to it.note })
    DisposableEffect(notes) { onDispose { notes.saveAll(lastNotes) } }
    // The Spotify button only with a connected account; the server says when the login lacks the right to save.
    val spotify by produceState(false, api) {
        value = try {
            api.spotifyAccount().account != null
        } catch (_: ApiException) {
            false
        }
    }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    /** Runs a change on the server, then shows the list as it is now; an error goes to the snackbar. */
    fun change(done: String? = null, action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
                done?.let { scope.launch { snackbar.showSnackbar(it) } }
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                model.refresh()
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
                                report, api,
                                note = notes.text(report),
                                onNote = { notes.edit(report, it) },
                                onPlay = onPlay,
                                onSpotify = if (!spotify) null else ({
                                    scope.launch {
                                        try {
                                            val liked = api.likeOnSpotify(report.id)
                                            snackbar.showSnackbar(
                                                if (liked.alreadyLiked) "„${liked.title}“ ist schon in deinen Spotify-Lieblingssongs"
                                                else "„${liked.title}“ ist jetzt in deinen Spotify-Lieblingssongs",
                                            )
                                        } catch (e: ApiException) {
                                            snackbar.showSnackbar(e.message ?: "Fehler")
                                        }
                                    }
                                }),
                                onEdit = onEdit,
                                onRetag = onRetag,
                                onResolve = { resolved ->
                                    change(if (resolved) "Erledigt" else "Wieder geöffnet") {
                                        // A note that cannot be saved must not vanish with a settled report.
                                        if (!notes.save(report)) throw ApiException("Nicht erledigt, die Notiz ist noch nicht gespeichert")
                                        api.updateReport(report.id, resolved = resolved)
                                        onReportedChanged(report.songId, !resolved)
                                    }
                                },
                                onDelete = {
                                    change("Meldung gelöscht") {
                                        notes.hold(report.id)
                                        api.deleteReport(report.id)
                                        notes.drop(report.id)
                                        if (report.resolvedAt == null) onReportedChanged(report.songId, false)
                                    }
                                },
                                onTrash = { song ->
                                    change("„${song.title}“ ist im Papierkorb") {
                                        if (!notes.save(report)) throw ApiException("Nicht verschoben, die Notiz ist noch nicht gespeichert")
                                        val result = api.trashSongs(listOf(song.id))
                                        if (result.moved == 0) throw ApiException(result.errors.firstOrNull() ?: "Nicht in den Papierkorb verschoben")
                                        // The song is gone: that settles the report, as on the web page.
                                        onReportedChanged(report.songId, false)
                                        if (report.resolvedAt == null) api.updateReport(report.id, resolved = true)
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
    note: String,
    onNote: (String) -> Unit,
    onPlay: (Song) -> Unit,
    /** Adds the song to the Spotify liked songs; null without a Spotify account. */
    onSpotify: (() -> Unit)?,
    onEdit: (String) -> Unit,
    onRetag: (String) -> Unit,
    onResolve: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onTrash: (Song) -> Unit,
) {
    val song = report.song
    val name = song?.title ?: report.title ?: report.songId
    var confirm by remember { mutableStateOf<String?>(null) }

    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(api.coverUrlOrNull(song?.coverId, 120), Modifier.size(48.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (song != null) listOfNotNull(song.artist, song.album).joinToString(" · ")
                        else listOfNotNull(report.artist, "nicht mehr in der Bibliothek").joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (song != null) IconButton(onClick = { onPlay(song) }) { Icon(Icons.Default.PlayArrow, "„$name“ abspielen") }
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
                note,
                // Longer than the server keeps only by shortening (repeated reports can make a note that long).
                { if (it.length <= MAX_NOTE || it.length < note.length) onNote(it) },
                Modifier.fillMaxWidth(),
                label = { Text("Notiz") },
                placeholder = { Text("z. B. falsche Version, Aussetzer bei 2:10") }, minLines = 1,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (song != null) {
                    OutlinedButton(onClick = { onEdit(song.id) }) {
                        Icon(Icons.Default.Edit, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Bearbeiten", Modifier.padding(start = 6.dp))
                    }
                    OutlinedButton(onClick = { onRetag(song.id) }) {
                        Icon(Icons.Default.AutoFixHigh, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Neu taggen", Modifier.padding(start = 6.dp))
                    }
                    OutlinedButton(onClick = { confirm = "trash" }) {
                        Icon(Icons.Default.DeleteOutline, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Papierkorb", Modifier.padding(start = 6.dp))
                    }
                }
                if (onSpotify != null) {
                    OutlinedButton(onClick = onSpotify) {
                        Icon(Icons.Default.FavoriteBorder, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Spotify-Lieblingssong", Modifier.padding(start = 6.dp))
                    }
                }
                if (report.resolvedAt == null) {
                    Button(onClick = { onResolve(true) }) {
                        Icon(Icons.Default.Check, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Erledigt", Modifier.padding(start = 6.dp))
                    }
                } else {
                    OutlinedButton(onClick = { onResolve(false) }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Wieder öffnen", Modifier.padding(start = 6.dp))
                    }
                }
                IconButton(onClick = { confirm = "delete" }) { Icon(Icons.Default.Delete, "Meldung zu „$name“ löschen") }
            }
        }
    }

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

private const val MAX_NOTE = 2000
