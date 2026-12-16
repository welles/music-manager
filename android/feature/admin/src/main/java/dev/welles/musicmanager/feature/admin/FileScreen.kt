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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.Candidate
import dev.welles.musicmanager.core.api.ExternalMatch
import dev.welles.musicmanager.core.api.FileDetail
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Tags
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** A candidate or match whose tags are shown as a preview, or that is about to be chosen or rebooked. */
private data class Choice(val title: String, val candidateKey: String? = null, val matchKey: String? = null)

/**
 * A file of the pipeline, like the web app's file page: listen to it, its tags (original and result), the MusicBrainz
 * candidates and the Spotify/Deezer/YouTube matches with preview, choose or (for a filed song) rebook, and approve,
 * search a release, retry or discard; below, the file and its history.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileScreen(
    api: MusicManagerApi,
    httpClient: OkHttpClient,
    snackbar: SnackbarHostState,
    /** Lives with the main screen: actions finish when the page is left. */
    scope: CoroutineScope,
    fileId: Int,
    onPauseMusic: () -> Unit,
    /** Opens manual tagging for this file. */
    onManualTag: () -> Unit,
    onBack: () -> Unit,
    /** Leaves the page after an action, but only while it is still shown (the user may have gone on meanwhile). */
    onLeave: () -> Unit,
) {
    val model = rememberLoad("file-$fileId") { api.file(fileId) }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    var preview by remember { mutableStateOf<Pair<Choice, Tags?>?>(null) }
    var ask by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var search by remember { mutableStateOf(false) }
    var externalSearch by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    fun run(done: String?, leave: Boolean = false, action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
                done?.let { scope.launch { snackbar.showSnackbar(it) } }
                if (leave) onLeave() else model.refresh()
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
                model.refresh()
            }
        }
    }

    fun showPreview(fileId: Int, choice: Choice) {
        if (previewing) return
        previewing = true
        scope.launch {
            try {
                preview = choice to api.previewChoice(fileId, choice.candidateKey, choice.matchKey)
            } catch (e: ApiException) {
                snackbar.showSnackbar(e.message ?: "Fehler")
            } finally {
                previewing = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Datei", maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { file ->
            // The header with the file's player stays outside the list: scrolling to the candidates keeps it playing.
            Column(Modifier.fillMaxSize()) {
            Header(file, api, httpClient, onPauseMusic)
            if (previewing) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Actions(
                            file,
                            onApprove = {
                                ask = "Die Datei mit den Tags des Ergebnisses einsortieren?" to {
                                    run("Wird einsortiert", leave = true) { api.approve(file.id) }
                                }
                            },
                            onSearch = { search = true },
                            onSearchExternal = { externalSearch = true },
                            onManualTag = onManualTag,
                            onRetry = { run("Wird erneut verarbeitet") { api.retry(file.id) } },
                            onDiscard = {
                                ask = "„${file.fileName}“ in den Papierkorb verschieben, ohne sie einzusortieren?" to {
                                    run("Verworfen", leave = true) { api.discard(file.id) }
                                }
                            },
                        )
                    }
                    item { TagsCard(file.original, file.final) }
                    if (file.candidates.isNotEmpty()) item { SectionTitle("MusicBrainz-Kandidaten (${file.candidates.size})") }
                    items(file.candidates.size, key = { "c-$it-${file.candidates[it].key}" }) { i ->
                        val c = file.candidates[i]
                        val choice = Choice("${c.release} (${listOfNotNull(c.date, c.country).joinToString(" · ")})", candidateKey = c.key)
                        CandidateCard(c, file) { action ->
                            when (action) {
                                "preview" -> showPreview(file.id, choice)
                                "choose" -> ask = "Mit „${choice.title}“ einsortieren?" to {
                                    run("Wird einsortiert", leave = true) { api.choose(file.id, candidateKey = c.key) }
                                }
                                "rebook" -> ask = "Den einsortierten Titel auf „${choice.title}“ umbuchen? Tags, Cover und Ort ändern sich." to {
                                    run("Umgebucht") { api.rebook(file.id, candidateKey = c.key) }
                                }
                            }
                        }
                    }
                    if (file.externalMatches.isNotEmpty()) item { SectionTitle("Spotify, Deezer, YouTube (${file.externalMatches.size})") }
                    items(file.externalMatches.size, key = { "m-$it-${file.externalMatches[it].key}" }) { i ->
                        val m = file.externalMatches[i]
                        val choice = Choice("${m.sourceName}: ${m.title}" + (m.album?.let { " ($it)" } ?: ""), matchKey = m.key)
                        MatchCard(m, file) { action ->
                            when (action) {
                                "preview" -> showPreview(file.id, choice)
                                "choose" -> ask = "Mit „${choice.title}“ einsortieren?" to {
                                    run("Wird einsortiert", leave = true) { api.choose(file.id, matchKey = m.key) }
                                }
                                "rebook" -> ask = "Den einsortierten Titel auf „${choice.title}“ umbuchen? Tags, Cover und Ort ändern sich." to {
                                    run("Umgebucht") { api.rebook(file.id, matchKey = m.key) }
                                }
                            }
                        }
                    }
                    file.ai?.let { ai ->
                        item {
                            InfoCard("KI-Vorschlag") {
                                Text(listOfNotNull(ai.artist, ai.title).joinToString(" – "))
                                ai.album?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                Text("Sicherheit ${(ai.confidence * 100).toInt()} %", style = MaterialTheme.typography.labelSmall)
                                ai.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                    item { FileInfo(file) }
                    if (file.events.isNotEmpty()) {
                        item { SectionTitle("Verlauf") }
                        items(file.events.size) { i ->
                            val e = file.events[i]
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                Text(
                                    e.message, style = MaterialTheme.typography.bodySmall,
                                    color = when (e.level) {
                                        "error" -> MaterialTheme.colorScheme.error
                                        "warning" -> MaterialTheme.colorScheme.tertiary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                Text(formatTime(e.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    item { Spacer(Modifier.size(24.dp)) }
                }
            }
            }

            preview?.let { (choice, tags) ->
                AlertDialog(
                    onDismissRequest = { preview = null },
                    title = { Text("Vorschau") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(choice.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TagLines(tags)
                        }
                    },
                    confirmButton = {
                        if (file.open) {
                            TextButton(onClick = {
                                preview = null
                                run("Wird einsortiert", leave = true) { api.choose(file.id, choice.candidateKey, choice.matchKey) }
                            }) { Text("Wählen") }
                        }
                    },
                    dismissButton = { TextButton(onClick = { preview = null }) { Text("Schließen") } },
                )
            }
            if (externalSearch) {
                val tags = file.cleaned ?: file.original
                ExternalSearchSheet(
                    api, file.id, initialQuery = listOfNotNull(tags?.artist, tags?.title).filter { it.isNotBlank() }.joinToString(" "),
                    alreadyAdded = file.externalMatches.map { it.key }.toSet(), spotifyConfigured = file.spotifyConfigured,
                    onDismiss = { externalSearch = false },
                    onAdded = { model.refresh() },
                )
            }
            if (search) {
                ReleaseSearchSheet(
                    api, listOf(file.id), initialQuery = releaseQuery(file.cleaned ?: file.original),
                    onDismiss = { search = false },
                    onAssign = { releaseId ->
                        search = false
                        run("Wird dem Release zugewiesen", leave = true) { api.assignRelease(listOf(file.id), releaseId) }
                    },
                )
            }
        }
    }

    ask?.let { (text, action) -> Confirm("Bestätigen", text, "Ausführen", { ask = null }) { ask = null; action() } }
}

@Composable
private fun Header(file: FileDetail, api: MusicManagerApi, client: OkHttpClient, onPauseMusic: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(api.fileCoverUrl(file.id, "original"), Modifier.size(56.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(file.fileName, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(file.folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    listOfNotNull(file.statusLabel, file.statusReason).joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                    color = if (file.status == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        if (!file.filed) FileAudio(api.fileAudioUrl(file.id), client, onPauseMusic)
    }
}

@Composable
private fun Actions(
    file: FileDetail, onApprove: () -> Unit, onSearch: () -> Unit, onSearchExternal: () -> Unit, onManualTag: () -> Unit, onRetry: () -> Unit,
    onDiscard: () -> Unit,
) {
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (file.canApprove) {
            Button(onClick = onApprove) {
                Icon(Icons.Default.Check, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Vorschau bestätigen", Modifier.padding(start = 6.dp))
            }
        }
        if (file.open) {
            OutlinedButton(onClick = onSearch) {
                Icon(Icons.Default.Search, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Release suchen", Modifier.padding(start = 6.dp))
            }
        }
        if (file.open || file.filed) {
            OutlinedButton(onClick = onSearchExternal) {
                Icon(Icons.Default.TravelExplore, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Spotify/Deezer suchen", Modifier.padding(start = 6.dp))
            }
        }
        if (file.open) {
            OutlinedButton(onClick = onManualTag) {
                Icon(Icons.Default.Edit, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Manuell taggen", Modifier.padding(start = 6.dp))
            }
        }
        if (file.open || file.status == "error") {
            OutlinedButton(onClick = onRetry) {
                Icon(Icons.Default.Replay, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Erneut verarbeiten", Modifier.padding(start = 6.dp))
            }
        }
        if (file.open) {
            IconButton(onClick = onDiscard) { Icon(Icons.Default.Delete, "Verwerfen", tint = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun TagsCard(original: Tags?, result: Tags?) {
    InfoCard("Tags") {
        Text("Original", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TagLines(original)
        if (result != null) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("Ergebnis", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            TagLines(result)
        }
    }
}

@Composable
private fun TagLines(tags: Tags?) {
    if (tags == null) {
        Text("–")
        return
    }
    Text(listOfNotNull(tags.artist, tags.title).joinToString(" – ").ifEmpty { "–" }, fontWeight = FontWeight.Medium)
    Text(
        listOfNotNull(
            tags.album,
            tags.albumArtist?.takeIf { it != tags.artist },
            tags.date,
            tags.trackNumber?.let { n -> "Titel $n" + (tags.trackCount?.let { "/$it" } ?: "") },
            tags.discNumber?.takeIf { (tags.discCount ?: 1) > 1 }?.let { "CD $it" },
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
    )
    val more = listOfNotNull(tags.genres.joinToString(", ").ifEmpty { null }, tags.label, tags.releaseCountry, tags.releaseType)
    if (more.isNotEmpty()) Text(more.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CandidateCard(c: Candidate, file: FileDetail, onAction: (String) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(12.dp)) {
            Cover(c.coverUrl, Modifier.size(64.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(c.release, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${c.artist} – ${c.title}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(c.date, c.country, c.type, c.formats.joinToString(", ").ifEmpty { null },
                        c.trackPosition?.let { p -> "Titel $p" + (c.trackCount?.let { "/$it" } ?: "") }).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "${c.score.toInt()} / ${c.maxScore.toInt()} Punkte" + if (c.selected) " · gewählt" else "",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
                ChoiceButtons(file, onAction)
            }
        }
    }
}

@Composable
private fun MatchCard(m: ExternalMatch, file: FileDetail, onAction: (String) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(12.dp)) {
            Cover(m.coverUrl, Modifier.size(64.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${m.artist} – ${m.title}", fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(m.album, m.releaseDate).joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                Text(
                    m.sourceName + if (m.fromTagLink) " · Link aus den Tags" else " · ${(m.score * 100).toInt()} % Übereinstimmung",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
                ChoiceButtons(file, onAction)
            }
        }
    }
}

/** Preview always; choose while the file waits for a decision, rebook once it is filed. */
@Composable
private fun ChoiceButtons(file: FileDetail, onAction: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { onAction("preview") }) {
            Icon(Icons.Default.Visibility, null, Modifier.size(ButtonDefaults.IconSize))
            Text("Vorschau", Modifier.padding(start = 4.dp))
        }
        if (file.open) {
            TextButton(onClick = { onAction("choose") }) {
                Icon(Icons.Default.Check, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Wählen", Modifier.padding(start = 4.dp))
            }
        } else if (file.filed) {
            TextButton(onClick = { onAction("rebook") }) {
                Icon(Icons.Default.SwapHoriz, null, Modifier.size(ButtonDefaults.IconSize))
                Text("Umbuchen", Modifier.padding(start = 4.dp))
            }
        }
    }
}

@Composable
private fun FileInfo(file: FileDetail) {
    InfoCard("Datei") {
        Text(file.relativePath, style = MaterialTheme.typography.bodySmall)
        Text(
            listOfNotNull(
                file.codec, file.bitrateKbps?.let { "$it kbit/s" }, file.durationSeconds?.let { formatDuration(it.toLong()) },
                "%.1f MB".format(file.fileSize / 1_048_576.0),
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        file.targetPath?.let { Text("Ziel: $it", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, Modifier.padding(start = 16.dp, top = 4.dp), style = MaterialTheme.typography.titleMedium)

@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
            content()
        }
    }
}
