package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import dev.welles.musicmanager.core.api.DuplicateFile
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * New files whose song is in the library already ("Duplikate"): a tap compares a file with its match; the same
 * recordings (only encoded differently) or very similar ones can be discarded in one go, keeping the library's version.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicatesScreen(
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onOpen: (Int) -> Unit,
    /** The check of the whole library for duplicates (the web page's tab "Bibliothek prüfen"). */
    onOpenLibrary: () -> Unit,
    onBack: () -> Unit,
) {
    val model = rememberLoad("duplicates") { api.duplicates() }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    var show by rememberSaveable { mutableStateOf("all") }
    var percent by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    fun run(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val text = action()
                scope.launch { snackbar.showSnackbar(text) }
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
                    title = { Text("Duplikate") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    actions = { IconButton(onClick = onOpenLibrary) { Icon(Icons.Default.ManageSearch, "Bibliothek auf Duplikate prüfen") } },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LoadContent(model, Modifier.padding(padding).fillMaxSize()) { page ->
            val limit = if (percent == 0) page.defaultPercent else percent
            val same = page.files.filter { it.safeToDiscard }
            val similar = page.files.filter { (it.audioPercent ?: 0) >= limit }
            val shown = when (show) {
                "same" -> same
                "check" -> page.files.filter { !it.safeToDiscard }
                else -> page.files
            }
            PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(show == "all", { show = "all" }, label = { Text("Alle (${page.files.size})") })
                            FilterChip(show == "same", { show = "same" }, label = { Text("Gleiche Aufnahme (${same.size})") })
                            FilterChip(show == "check", { show = "check" }, label = { Text("Prüfen (${page.files.size - same.size})") })
                        }
                    }
                    if (page.files.isNotEmpty()) {
                        item {
                            OutlinedCard(Modifier.fillMaxWidth().padding(16.dp)) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Auf einmal verwerfen", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Die neuen Dateien kommen in den Papierkorb, die vorhandenen Versionen bleiben, wie sie sind.",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        OutlinedButton(enabled = !busy && same.isNotEmpty(), onClick = {
                                            confirm = "Bei ${same.size} neuen Dateien ist das Audio dasselbe wie in der Bibliothek, nur anders kodiert. " +
                                                "Die neuen verwerfen?" to {
                                                    run { "${api.discardSameAudio(same.map { it.id }).done} neue Dateien verworfen" }
                                                }
                                        }) {
                                            Icon(Icons.Default.DeleteSweep, null, Modifier.size(18.dp))
                                            Text("Gleiche (${same.size})", Modifier.padding(start = 6.dp))
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = { percent = (limit - 1).coerceAtLeast(MIN_PERCENT) }) { Icon(Icons.Default.Remove, "Weniger") }
                                            Text("ab $limit %")
                                            IconButton(onClick = { percent = (limit + 1).coerceAtMost(100) }) { Icon(Icons.Default.Add, "Mehr") }
                                            OutlinedButton(enabled = !busy && similar.isNotEmpty(), onClick = {
                                                confirm = "Bei ${similar.size} neuen Dateien ist das Audio zu mindestens $limit % dasselbe wie bei einer " +
                                                    "gleich langen Datei in der Bibliothek. Die neuen verwerfen?" to {
                                                        run { "${api.discardSimilar(similar.map { it.id }, limit).done} neue Dateien verworfen" }
                                                    }
                                            }) { Text("Verwerfen (${similar.size})") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (shown.isEmpty()) {
                        item { Text("Keine Duplikate.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    items(shown, key = { it.id }) { file ->
                        DuplicateRow(file, api) { onOpen(file.id) }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
                    item { Spacer(Modifier.size(24.dp)) }
                }
            }
        }
    }

    confirm?.let { (text, action) -> Confirm("Verwerfen", text, "Verwerfen", { confirm = null }) { confirm = null; action() } }
}

@Composable
private fun DuplicateRow(file: DuplicateFile, api: MusicManagerApi, onClick: () -> Unit) {
    val match = file.matches.firstOrNull { it.kind == "duplicate" }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(api.fileCoverUrl(file.id, "original"), Modifier.size(48.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                listOfNotNull(file.tags?.artist, file.tags?.title).joinToString(" – ").ifEmpty { file.fileName },
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Vorhanden: " + (match?.relativePath ?: "–"), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    file.audioPercent?.let { "$it % gleich" },
                    if (file.safeToDiscard) "gleiche Aufnahme" else "prüfen",
                    match?.reason,
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = if (file.safeToDiscard) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val MIN_PERCENT = 50
