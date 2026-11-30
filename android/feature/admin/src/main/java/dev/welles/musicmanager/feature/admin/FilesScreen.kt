package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.FileStatusCount
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.feature.library.Load
import dev.welles.musicmanager.feature.library.LoadContent
import dev.welles.musicmanager.feature.library.rememberLoad
import kotlinx.coroutines.delay

/**
 * "Alle Dateien", as on the web page: every file the pipeline knows, newest first, filtered by status and searched in
 * the inbox and target paths. A tap opens the file page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    api: MusicManagerApi,
    /** The statuses shown at first, e.g. from a tile of the overview; empty for all. */
    initialStatuses: Set<String>,
    onOpenFile: (Int) -> Unit,
    onBack: () -> Unit,
) {
    var statuses by rememberSaveable { mutableStateOf(initialStatuses.toList()) }
    var typed by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    // The search follows the typing a moment after it stops.
    LaunchedEffect(typed) {
        delay(SEARCH_DELAY_MS)
        query = typed.trim()
    }
    val selected = statuses.toSet()
    val model = rememberLoad("files-${statuses.sorted()}-$query") { api.files(selected, query) }
    val refreshing by model.refreshing.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    // The chips stay while another filter loads (and after an error): the last counts the server sent.
    var counts by remember { mutableStateOf(emptyList<FileStatusCount>()) }
    LaunchedEffect(state) { (state as? Load.Done)?.value?.let { counts = it.statuses } }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alle Dateien") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                typed, { typed = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text("Suchen") }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (typed.isNotEmpty()) IconButton(onClick = { typed = "" }) { Icon(Icons.Default.Clear, "Leeren") } },
            )
            // Only statuses that occur (or are chosen): the pipeline has many that are mostly empty.
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                counts.filter { it.count > 0 || it.status in selected }.forEach { s ->
                    FilterChip(
                        s.status in selected,
                        { statuses = if (s.status in selected) statuses - s.status else statuses + s.status },
                        label = { Text("${s.label} (${s.count})") },
                    )
                }
            }
            LoadContent(model, Modifier.fillMaxSize()) { page ->
                PullToRefreshBox(refreshing, onRefresh = model::refresh, modifier = Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (page.files.isEmpty()) {
                            item { Text("Keine Dateien.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        items(page.files, key = { it.id }) { file ->
                            RecentRow(file) { onOpenFile(file.id) }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        }
                        if (page.truncated) {
                            item {
                                Text(
                                    "Nur die neuesten ${page.files.size} – die Suche findet auch ältere.", Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val SEARCH_DELAY_MS = 400L
