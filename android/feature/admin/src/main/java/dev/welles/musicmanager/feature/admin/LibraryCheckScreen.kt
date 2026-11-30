package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.LibraryProblem
import dev.welles.musicmanager.core.api.LibraryTrack
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The library's files and their problems, as in the web page's list of titles: a filter per problem (old rules,
 * edited outside, no cover …), a search, and for the chosen files edit, retag or trash. "Alle neu taggen" retags all
 * files of the problem shown.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryCheckScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    /** The problem shown at first (camelCase), or null for all files. */
    initialProblem: String?,
    onEdit: (songIds: List<String>, entryIds: List<Int>) -> Unit,
    /** A retag preview was started: on to its page. */
    onRetag: () -> Unit,
    onBack: () -> Unit,
) {
    var problem by rememberSaveable { mutableStateOf(initialProblem) }
    var typed by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(typed) {
        delay(SEARCH_DELAY_MS)
        query = typed.trim()
    }
    val model = rememberLoad("library-$problem-$query") { api.libraryTracks(problem, query) }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val page = (state as? Load.Done)?.value
    var counts by remember { mutableStateOf(emptyList<LibraryProblem>()) }
    LaunchedEffect(page) { page?.let { counts = it.problems } }
    var selected by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // Only files that are listed can stay chosen (another filter, a reload).
    LaunchedEffect(page) { page?.let { p -> selected = selected.filter { id -> p.tracks.any { it.entryId == id } } } }
    val chosen = page?.tracks.orEmpty().filter { it.entryId in selected }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                busy = false
            }
        }
    }

    fun retag(entries: List<Int>) = run {
        api.previewRetagFiles(entries, discardOutsideEdits = false)
        selected = emptyList()
        onRetag()
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(if (selected.isEmpty()) "Bibliothek prüfen" else "${selected.size} ausgewählt") },
                    navigationIcon = {
                        if (selected.isEmpty()) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                        else IconButton(onClick = { selected = emptyList() }) { Icon(Icons.Default.Close, "Auswahl aufheben") }
                    },
                    actions = {
                        if (selected.isNotEmpty()) {
                            IconButton(onClick = { selected = page?.tracks.orEmpty().map { it.entryId } }) { Icon(Icons.Default.SelectAll, "Alle auswählen") }
                        }
                    },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            if (chosen.isNotEmpty()) {
                BottomAppBar(windowInsets = WindowInsets(0)) {
                    // By entry: short IDs, so even a large selection fits into the request.
                    IconButton(enabled = !busy, onClick = { onEdit(emptyList(), chosen.map { it.entryId }) }) { Icon(Icons.Default.Edit, "Bearbeiten") }
                    IconButton(enabled = !busy, onClick = { retag(chosen.map { it.entryId }) }) { Icon(Icons.Default.AutoFixHigh, "Neu taggen") }
                    Spacer(Modifier.weight(1f))
                    val songs = chosen.mapNotNull { it.songId }
                    IconButton(enabled = !busy && songs.isNotEmpty(), onClick = {
                        confirm = "${songs.size} Titel aus der Bibliothek in den Papierkorb verschieben?" to {
                            run {
                                val r = api.trashSongs(songs)
                                selected = emptyList()
                                val errors = if (r.errors.isEmpty()) "" else " – ${r.errors.size} nicht verschoben: ${r.errors.take(2).joinToString("; ")}"
                                scope.launch { snackbar.showSnackbar("${r.moved} Titel im Papierkorb$errors") }
                                model.refresh()
                            }
                        }
                    }) { Icon(Icons.Default.DeleteOutline, "In den Papierkorb", tint = MaterialTheme.colorScheme.error) }
                }
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                typed, { typed = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text("Titel, Künstler, Album oder Pfad") }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (typed.isNotEmpty()) IconButton(onClick = { typed = "" }) { Icon(Icons.Default.Clear, "Leeren") } },
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(problem == null, { problem = null }, label = { Text("Alle (${page?.total ?: "…"})") })
                counts.filter { it.count > 0 || it.problem == problem }.forEach { p ->
                    FilterChip(problem == p.problem, { problem = if (problem == p.problem) null else p.problem }, label = { Text("${p.label} (${p.count})") })
                }
            }
            LoadContent(model, Modifier.fillMaxSize()) { tracks ->
                PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        val current = problem
                        // As on the web page: only what retagging can mend (new rules, edits made outside).
                        if (current in retaggable && tracks.tracks.isNotEmpty() && selected.isEmpty()) {
                            item {
                                val entry = counts.firstOrNull { it.problem == current }
                                val label = entry?.label ?: current
                                val count = if (query.isEmpty()) entry?.count ?: tracks.tracks.size else null
                                OutlinedButton(
                                    onClick = {
                                        val what = if (count != null) "Alle $count Dateien mit „$label“" else "Alle Dateien mit „$label“, die zur Suche passen,"
                                        confirm = "$what neu taggen? Erst kommt eine Vorschau." to {
                                            run {
                                                api.previewRetagProblem(current!!, query)
                                                selected = emptyList()
                                                onRetag()
                                            }
                                        }
                                    },
                                    enabled = !busy, modifier = Modifier.padding(horizontal = 16.dp),
                                ) {
                                    Icon(Icons.Default.AutoFixHigh, null)
                                    Text("Alle neu taggen", Modifier.padding(start = 6.dp))
                                }
                            }
                        }
                        if (tracks.tracks.isEmpty()) {
                            item { Text("Keine Dateien.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        items(tracks.tracks, key = { it.entryId }) { t ->
                            TrackRow(t, counts, t.entryId in selected, selecting = selected.isNotEmpty()) {
                                selected = if (t.entryId in selected) selected - t.entryId else selected + t.entryId
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        }
                        if (tracks.truncated) {
                            item {
                                Text("Nur die ersten ${tracks.tracks.size} – die Suche grenzt weiter ein.", Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    confirm?.let { (text, action) -> Confirm("Bestätigen", text, "Ausführen", { confirm = null }) { confirm = null; action() } }
}

/** A file with its problems; a tap or long press chooses it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(t: LibraryTrack, labels: List<LibraryProblem>, selected: Boolean, selecting: Boolean, onToggle: () -> Unit) {
    ListItem(
        modifier = Modifier.combinedClickable(onClick = onToggle, onLongClick = onToggle)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
        colors = ListItemDefaults.colors(containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
        leadingContent = if (selecting) ({ Checkbox(selected, { onToggle() }) }) else null,
        headlineContent = { Text(t.title ?: t.relativePath.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(listOfNotNull(t.artist, t.album).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (t.problems.isNotEmpty()) {
                    Text(
                        t.problems.joinToString(" · ") { p -> labels.firstOrNull { it.problem == p }?.label ?: p },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        },
    )
}

private const val SEARCH_DELAY_MS = 400L

/** The problems retagging mends: "alte Regeln" and "extern geändert". */
private val retaggable = setOf("oldRules", "editedOutside")
