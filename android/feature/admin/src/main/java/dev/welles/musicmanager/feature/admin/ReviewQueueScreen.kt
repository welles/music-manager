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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ReviewFile
import dev.welles.musicmanager.core.api.Tags
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val statusFilters = listOf("needsReview" to "Prüfen", "notInMusicBrainz" to "Nicht in MusicBrainz", "error" to "Fehler")

private val perfectSources = listOf("deezer" to "Deezer", "spotify" to "Spotify")

/**
 * The review queue ("Prüfwarteschlange"): files that wait for a decision, with their best candidate. A tap opens the
 * file; a long press selects files for the batch actions (assign a release, take the best match, retry, discard).
 * The 100 % buttons file every file without a MusicBrainz candidate that has a perfect Deezer or Spotify match.
 * Batches that take long run on the server; the list follows them for a while.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ReviewQueueScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    /** Lives with the main screen: actions finish when the page is left. */
    scope: CoroutineScope,
    initialStatus: String?,
    onOpenFile: (Int) -> Unit,
    /** Opens manual tagging for these files. */
    onManualTag: (List<Int>) -> Unit,
    onBack: () -> Unit,
) {
    val model = rememberLoad("review") { api.reviewQueue() }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val queue = (state as? Load.Done)?.value
    var statuses by rememberSaveable { mutableStateOf(setOfNotNull(initialStatus)) }
    var selected by rememberSaveable { mutableStateOf(emptySet<Int>()) }
    var busy by remember { mutableStateOf(false) }

    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var searchFor by remember { mutableStateOf<List<ReviewFile>?>(null) }
    var minScore by rememberSaveable { mutableStateOf<Double?>(null) }
    var scoredDialog by remember { mutableStateOf<Pair<List<Double>, Double>?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // While a batch runs on the server, the list is loaded again every few seconds (not after a failed load: that would
    // show the spinner each time).
    val running = queue?.batch?.running == true
    LaunchedEffect(running) {
        while (running) {
            delay(FOLLOW_MS)
            if (model.state.value is Load.Done) model.refresh()
        }
    }

    val shown = queue?.files.orEmpty().filter { statuses.isEmpty() || it.status in statuses }
    // A selection only ever holds files that are shown: filed elsewhere, or filtered away, they drop out.
    LaunchedEffect(queue, statuses) {
        if (queue != null) selected = selected.intersect(shown.map { it.id }.toSet())
    }
    val selectedFiles = shown.filter { it.id in selected }

    fun run(action: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()?.let { scope.launch { snackbar.showSnackbar(it) } }
                selected = emptySet()
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
            } finally {
                busy = false
                model.refresh()
            }
        }
    }

    fun started(files: Int, what: String): String =
        (if (files > 0) "$files Datei(en): $what" else what) + " – läuft auf dem Server"

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(if (selected.isEmpty()) "Prüfwarteschlange" else "${selected.size} ausgewählt") },
                    navigationIcon = {
                        if (selected.isEmpty()) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                        else IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Default.Close, "Auswahl aufheben") }
                    },
                    actions = {
                        if (selected.isNotEmpty()) {
                            IconButton(onClick = { selected = shown.map { it.id }.toSet() }) { Icon(Icons.Default.SelectAll, "Alle auswählen") }
                        }
                    },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            if (selectedFiles.isNotEmpty()) {
                BottomAppBar(windowInsets = WindowInsets(0)) {
                    IconButton(onClick = { searchFor = selectedFiles }, enabled = !busy) { Icon(Icons.Default.Search, "Release zuweisen") }
                    val withMatches = selectedFiles.filter { it.externalMatches > 0 }
                    IconButton(
                        onClick = { run { started(api.applyExternal(withMatches.map { it.id }).files, "besten Vorschlag übernehmen") } },
                        enabled = !busy && !running && withMatches.isNotEmpty(),
                    ) { Icon(Icons.Default.TravelExplore, "Besten Vorschlag übernehmen") }
                    IconButton(enabled = !busy, onClick = {
                        val ids = selectedFiles.map { it.id }
                        run {
                            ids.forEach { api.retry(it) }
                            "${ids.size} Datei(en) werden erneut verarbeitet"
                        }
                    }) { Icon(Icons.Default.Replay, "Erneut verarbeiten") }
                    IconButton(enabled = !busy, onClick = { onManualTag(selectedFiles.map { it.id }) }) {
                        Icon(Icons.Default.Edit, "Manuell taggen")
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(enabled = !busy, onClick = {
                        val ids = selectedFiles.map { it.id }
                        confirm = "${ids.size} Datei(en) in den Papierkorb verschieben, ohne sie einzusortieren?" to {
                            run {
                                ids.forEach { api.discard(it) }
                                "${ids.size} Datei(en) verworfen"
                            }
                        }
                    }) { Icon(Icons.Default.Delete, "Verwerfen", tint = MaterialTheme.colorScheme.error) }
                }
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { q ->
            PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            statusFilters.forEach { (key, label) ->
                                val count = q.files.count { it.status == key }
                                FilterChip(key in statuses, { statuses = if (key in statuses) statuses - key else statuses + key }, label = { Text("$label ($count)") })
                            }
                        }
                    }
                    q.batch?.let { batch -> item { BatchCard(batch) } }
                    if (q.perfect.values.any { it > 0 } || q.scores.isNotEmpty()) {
                        item {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (q.scores.isNotEmpty()) {
                                    val threshold = minScore ?: q.defaultMinScore
                                    OutlinedButton(enabled = !busy && !running, onClick = { scoredDialog = q.scores to threshold }) {
                                        Icon(Icons.Default.DoneAll, null, Modifier.size(18.dp))
                                        Text(
                                            "MusicBrainz ab ${threshold.toInt()} P. + KI (${q.scores.count { it >= threshold }})",
                                            Modifier.padding(start = 6.dp),
                                        )
                                    }
                                }
                                perfectSources.forEach { (source, name) ->
                                    val count = q.perfect[source] ?: 0
                                    OutlinedButton(
                                        enabled = count > 0 && !busy && !running,
                                        onClick = {
                                            confirm = "$count Datei(en) ohne MusicBrainz-Fund mit den Tags und dem Cover ihres 100-%-Treffers von $name einsortieren?" to {
                                                run { started(api.applyPerfect(source).files, "100-%-Treffer von $name übernehmen") }
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Default.DoneAll, null, Modifier.size(18.dp))
                                        Text("$name 100 % ($count)", Modifier.padding(start = 6.dp))
                                    }
                                }
                            }
                        }
                    }
                    if (shown.isEmpty()) {
                        item { Text("Nichts zu prüfen.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    var lastFolder: String? = null
                    shown.forEach { file ->
                        if (file.folder != lastFolder) {
                            lastFolder = file.folder
                            item(key = "folder-${file.folder}") {
                                Text(
                                    file.folder.ifEmpty { "Eingang (lose Dateien)" },
                                    Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        item(key = file.id) {
                            ReviewRow(
                                file, api, selected = file.id in selected, selecting = selected.isNotEmpty(),
                                onClick = { if (selected.isEmpty()) onOpenFile(file.id) else selected = selected.toggle(file.id) },
                                onLongClick = { selected = selected.toggle(file.id) },
                            )
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        }
                    }
                    item { Spacer(Modifier.size(24.dp)) }
                }
            }
        }
    }

    scoredDialog?.let { (scores, initial) ->
        ScoredDialog(scores, initial, onDismiss = { scoredDialog = null }) { threshold ->
            scoredDialog = null
            minScore = threshold
            run { started(api.applyScored(threshold).files, "MusicBrainz-Kandidaten ab ${threshold.toInt()} Punkten übernehmen") }
        }
    }
    confirm?.let { (text, action) ->
        Confirm("Bestätigen", text, "Ausführen", { confirm = null }) { confirm = null; action() }
    }
    searchFor?.takeIf { it.isNotEmpty() }?.let { files ->
        ReleaseSearchSheet(
            api, files.map { it.id }, initialQuery = releaseQuery(files.first().original),
            onDismiss = { searchFor = null },
            onAssign = { releaseId ->
                searchFor = null
                run { started(api.assignRelease(files.map { it.id }, releaseId).files, "Release zuweisen") }
            },
        )
    }
}

private fun Set<Int>.toggle(id: Int) = if (id in this) this - id else this + id

/** What to search MusicBrainz for: the album (or title) and its artist. */
internal fun releaseQuery(tags: Tags?): String =
    listOfNotNull(tags?.album ?: tags?.title, tags?.albumArtist ?: tags?.artist).filter { it.isNotBlank() }.joinToString(" ")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReviewRow(
    file: ReviewFile,
    api: MusicManagerApi,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Auswählen")
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) Checkbox(selected, { onClick() })
        Cover(api.fileCoverUrl(file.id, "original"), Modifier.size(48.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val original = file.original
            Text(
                listOfNotNull(original?.artist, original?.title).joinToString(" – ").ifEmpty { file.fileName },
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(bestChoice(file), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            file.aiCheck?.let { check ->
                Text(
                    (if (check.fits) "KI: passt" else "KI: passt nicht") + (check.reasoning?.let { " – $it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (check.fits) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            Text(
                listOfNotNull(file.statusLabel, file.statusReason).joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                color = if (file.status == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Threshold for the "MusicBrainz ab … Punkten" button, with the number of files it takes at each value. */
@Composable
private fun ScoredDialog(scores: List<Double>, initial: Double, onDismiss: () -> Unit, onApply: (Double) -> Unit) {
    var threshold by remember { mutableStateOf(initial.toFloat()) }
    // The slider's ticks are floats (99.99999…): round once, and use that for the label, the count and the request.
    val value = (threshold / 5).roundToInt() * 5.0
    val count = scores.count { it >= value }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("MusicBrainz-Kandidaten übernehmen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Mindestens ${value.toInt()} Punkte (Maximum je nach Tags meist 130–185) und die KI-Vorprüfung sagt „passt“.")
                Slider(threshold, { threshold = it }, valueRange = 60f..170f, steps = 21)
                Text("$count Datei(en) werden mit ihrem besten Kandidaten einsortiert.", fontWeight = FontWeight.Medium)
            }
        },
        confirmButton = { TextButton(onClick = { onApply(value) }, enabled = count > 0) { Text("Übernehmen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** What the file would most likely become: the best MusicBrainz candidate, else the best external match or the AI guess. */
private fun bestChoice(file: ReviewFile): String {
    file.bestCandidate?.let { c ->
        return "MusicBrainz: ${c.artist} – ${c.release}" + (c.date?.let { " ($it)" } ?: "") +
            " · ${c.score.toInt()}/${c.maxScore.toInt()} Punkte · ${file.candidates} Kandidaten"
    }
    file.bestExternal?.let { m ->
        return "${m.sourceName}: ${m.artist} – ${m.title}" + (m.album?.let { " ($it)" } ?: "") +
            (if (m.fromTagLink) " · Link aus den Tags" else " · ${(m.score * 100).toInt()} %") + " · ${file.externalMatches} Treffer"
    }
    file.ai?.let { return "KI: ${it.artist} – ${it.title}" }
    return "Kein Kandidat"
}

private const val FOLLOW_MS = 4_000L

/** The batch that runs (with a bar), or the last one with what went wrong. */
@Composable
private fun BatchCard(batch: dev.welles.musicmanager.core.api.BatchState) {
    androidx.compose.material3.OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val files = if (batch.files > 0) " (${batch.files} Datei(en))" else ""
            if (batch.running) {
                Text("Läuft: ${batch.what}$files", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Text(
                    "Fertig ${formatTime(batch.at)}: ${batch.what}$files" + if (batch.problems.isEmpty()) " – ohne Probleme" else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                batch.problems.take(MAX_PROBLEMS).forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (batch.problems.size > MAX_PROBLEMS) {
                    Text("… und ${batch.problems.size - MAX_PROBLEMS} weitere", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private const val MAX_PROBLEMS = 5
