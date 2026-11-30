package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.LibraryDuplicateEntry
import dev.welles.musicmanager.core.api.LibraryDuplicateGroup
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Duplicates within the library, as the web page's tab "Bibliothek prüfen" of "Duplikate": check the whole library
 * for files that are the same recording, listen to them, keep one (the others go to the trash) or mark a group as
 * no duplicate.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryDuplicatesScreen(
    api: MusicManagerApi,
    httpClient: OkHttpClient,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onPauseMusic: () -> Unit,
    onBack: () -> Unit,
) {
    val model = rememberLoad("library-duplicates") { api.libraryDuplicates() }
    val state by model.state.collectAsStateWithLifecycle()
    val check = (state as? Load.Done)?.value
    var busy by remember { mutableStateOf(false) }
    var listening by rememberSaveable { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // While the check runs, its progress is followed (only while the page is seen).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(check?.running) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while ((model.state.value as? Load.Done)?.value?.running == true) {
                delay(POLL_MS)
                model.refresh()
            }
        }
    }

    fun run(done: String?, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
                done?.let { scope.launch { snackbar.showSnackbar(it) } }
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
                    title = { Text("Duplikate in der Bibliothek") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { c ->
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { run(null) { api.scanLibraryDuplicates() } }, enabled = !busy && !c.running) {
                            Icon(Icons.Default.ManageSearch, null)
                            Text("Bibliothek auf Duplikate prüfen", Modifier.padding(start = 6.dp))
                        }
                        when {
                            c.running -> {
                                LinearProgressIndicator(progress = { if (c.total > 0) c.progress / c.total.toFloat() else 0f }, modifier = Modifier.fillMaxWidth())
                                Text("${c.progress} / ${c.total}", style = MaterialTheme.typography.bodySmall)
                            }
                            c.finished != null -> Text("${c.groups.size} Gruppen gefunden (geprüft ${formatTime(c.finished!!)})", style = MaterialTheme.typography.bodySmall)
                            else -> Text("Noch nicht geprüft.", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            "Vergleicht alle Dateien der Bibliothek nach MusicBrainz-ID, Fingerabdruck sowie Künstler/Titel und Dauer. Andere Versionen " +
                                "(Remix, Live, Remaster …) zählen nicht als Duplikat.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(c.groups, key = { it.key }) { group ->
                    GroupCard(
                        // While a check runs, its result replaces these groups: no decisions on the old ones.
                        group, api, httpClient, onPauseMusic, enabled = !busy && !c.running, listening = listening == group.key,
                        onListen = { listening = if (listening == group.key) null else group.key },
                        onKeep = { keep ->
                            val others = group.entries.filter { it.entryId != keep.entryId }.joinToString(", ") { it.relativePath }
                            confirm = "${keep.relativePath} bleibt. In den Papierkorb: $others" to {
                                if (listening == group.key) listening = null
                                run("Datei(en) in den Papierkorb verschoben.") { api.keepLibraryDuplicate(group.key, keep.entryId) }
                            }
                        },
                        onDismiss = { run("Gruppe als „kein Duplikat“ markiert.") { api.dismissLibraryDuplicate(group.key) } },
                    )
                }
            }
        }
    }

    confirm?.let { (text, action) -> Confirm("Diese Datei behalten", text, "Behalten", { confirm = null }) { confirm = null; action() } }
}

@Composable
private fun GroupCard(
    group: LibraryDuplicateGroup,
    api: MusicManagerApi,
    httpClient: OkHttpClient,
    onPauseMusic: () -> Unit,
    enabled: Boolean,
    listening: Boolean,
    onListen: () -> Unit,
    onKeep: (LibraryDuplicateEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val first = group.entries.firstOrNull()
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${first?.artist.orEmpty()} – ${first?.title.orEmpty()}", fontWeight = FontWeight.Medium)
            Text(group.reasons.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            group.entries.forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(e.relativePath, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    Text(
                        listOfNotNull(
                            e.album, e.codec, e.bitrateKbps?.let { "$it kbps" }, e.durationSeconds?.let { formatDuration(it.toLong()) },
                            "%.1f MB".format(e.fileSize / 1_048_576.0), e.tagSource ?: "–",
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (listening) FileAudio(api.libraryAudioUrl(e.entryId), httpClient, onPauseMusic)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onKeep(e) }, enabled = enabled) { Text("Diese behalten") }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onListen) {
                    Icon(Icons.Default.Headphones, null)
                    Text(if (listening) "Player schließen" else "Anhören", Modifier.padding(start = 6.dp))
                }
                OutlinedButton(onClick = onDismiss, enabled = enabled) {
                    Icon(Icons.Default.DoNotDisturb, null)
                    Text("Kein Duplikat", Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

private const val POLL_MS = 1_000L
