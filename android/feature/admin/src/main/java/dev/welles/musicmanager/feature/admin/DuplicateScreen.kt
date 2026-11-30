package dev.welles.musicmanager.feature.admin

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.DuplicateFile
import dev.welles.musicmanager.core.api.DuplicateMatch
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * A new file next to the library file it may duplicate: tags and audio side by side, both to listen to, and the three
 * decisions of the web page: keep the new one (it takes over the song ID, plays and favorites), keep the existing one
 * (the new one goes to the trash) or keep both.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicateScreen(
    api: MusicManagerApi,
    httpClient: OkHttpClient,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    fileId: Int,
    onPauseMusic: () -> Unit,
    onBack: () -> Unit,
    /** Leaves the page after a decision, but only while it is still shown. */
    onLeave: () -> Unit,
) {
    val model = rememberLoad("duplicate-$fileId") { api.duplicates().files.firstOrNull { it.id == fileId } ?: throw ApiException("Nicht mehr offen", 404) }
    var matchId by rememberSaveable { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    fun decide(decision: String, entryId: Int?, done: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                api.resolveDuplicate(fileId, decision, entryId)
                scope.launch { snackbar.showSnackbar(done) }
                onLeave()
            } catch (e: ApiException) {
                scope.launch { snackbar.showSnackbar(e.message ?: "Fehler") }
                model.refresh()
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Duplikat") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { file ->
            val duplicates = file.matches.filter { it.kind == "duplicate" }
            val match = duplicates.firstOrNull { it.libraryEntryId == matchId } ?: duplicates.firstOrNull()
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(file.fileName, fontWeight = FontWeight.Medium)
                if (duplicates.size > 1) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        duplicates.forEach { m ->
                            FilterChip(m == match, { matchId = m.libraryEntryId }, label = { Text(m.relativePath.substringAfterLast('/')) })
                        }
                    }
                }
                if (match != null) {
                    Text(match.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
                    (match.audioCheck ?: "Audio noch nicht verglichen").let {
                        Text(
                            it, style = MaterialTheme.typography.bodyMedium,
                            color = when (match.sameAudio) {
                                true -> MaterialTheme.colorScheme.primary
                                false -> MaterialTheme.colorScheme.error
                                null -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Compare(file, match, api)
                    Text("Anhören", style = MaterialTheme.typography.titleSmall)
                    Text("Neu", style = MaterialTheme.typography.labelMedium)
                    FileAudio(api.fileAudioUrl(file.id), httpClient, onPauseMusic)
                    Text("Vorhanden", style = MaterialTheme.typography.labelMedium)
                    FileAudio(api.libraryAudioUrl(match.libraryEntryId), httpClient, onPauseMusic)

                    Button(enabled = !busy, onClick = {
                        confirm = "Die vorhandene Datei kommt in den Papierkorb. Die neue übernimmt ihre Song-ID: Wiedergaben, Favoriten und " +
                            "Playlist-Einträge bleiben erhalten." to { decide("keepNew", match.libraryEntryId, "Neue Version wird einsortiert") }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.SwapHoriz, null, Modifier.size(ButtonDefaults.IconSize))
                        Text("Neue behalten (ersetzen)", Modifier.padding(start = 6.dp))
                    }
                }
                OutlinedButton(enabled = !busy, onClick = {
                    confirm = "Die neue Datei kommt in den Papierkorb." to { decide("keepExisting", null, "Vorhandene Version behalten") }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Inventory2, null, Modifier.size(ButtonDefaults.IconSize))
                    Text("Vorhandene behalten", Modifier.padding(start = 6.dp))
                }
                OutlinedButton(enabled = !busy, onClick = {
                    confirm = "Die neue Datei wird zusätzlich einsortiert." to { decide("keepBoth", null, "Beide Versionen werden behalten") }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.LibraryAdd, null, Modifier.size(ButtonDefaults.IconSize))
                    Text("Beide behalten", Modifier.padding(start = 6.dp))
                }

                val others = file.matches.filter { it.kind == "otherVersion" }
                if (others.isNotEmpty()) {
                    Text("Mögliche andere Versionen (kein Duplikat)", style = MaterialTheme.typography.titleSmall)
                    others.forEach { o ->
                        Text("${o.relativePath} · ${o.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    confirm?.let { (text, action) -> Confirm("Entscheiden", text, "Ausführen", { confirm = null }) { confirm = null; action() } }
}

/** The new file and the library file side by side, row by row as on the web page. */
@Composable
private fun Compare(file: DuplicateFile, match: DuplicateMatch, api: MusicManagerApi) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row {
                Column(Modifier.weight(1f)) {
                    Text("Neu", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Cover(api.fileCoverUrl(file.id, "original"), Modifier.size(72.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("Vorhanden", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Cover(api.libraryCoverUrl(match.libraryEntryId), Modifier.size(72.dp))
                }
            }
            val tags = file.tags
            CompareLine("Titel", tags?.title, match.title)
            CompareLine("Künstler", tags?.artist, match.artist)
            CompareLine("Album", tags?.album, match.album)
            CompareLine("Datum", tags?.date, match.date)
            CompareLine("Format", file.codec, match.codec)
            CompareLine("Bitrate", file.bitrateKbps?.let { "$it kbps" }, match.bitrateKbps?.let { "$it kbps" })
            CompareLine("Dauer", file.durationSeconds?.let { formatDuration(it.toLong()) }, match.durationSeconds?.let { formatDuration(it.toLong()) })
            CompareLine("Größe", mb(file.fileSize), mb(match.fileSize))
            CompareLine("Quelle", file.source, match.tagSource ?: "nicht von diesem Tool")
        }
    }
}

@Composable
private fun CompareLine(label: String, new: String?, existing: String?) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            val differs = !new.equals(existing, ignoreCase = true)
            Text(new ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                fontWeight = if (differs) FontWeight.SemiBold else FontWeight.Normal)
            Text(existing ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                fontWeight = if (differs) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

private fun mb(bytes: Long): String? = if (bytes <= 0) null else "%.1f MB".format(bytes / 1_048_576.0)
