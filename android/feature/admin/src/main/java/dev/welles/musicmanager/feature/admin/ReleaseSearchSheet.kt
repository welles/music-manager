package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ReleaseHit
import dev.welles.musicmanager.core.ui.Cover

/**
 * "Release suchen": a MusicBrainz release search; choosing a release files the given files with it (the server matches
 * each file to its track on the release).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReleaseSearchSheet(api: MusicManagerApi, fileIds: List<Int>, initialQuery: String, onDismiss: () -> Unit, onAssign: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var run by remember { mutableIntStateOf(if (initialQuery.isBlank()) 0 else 1) }
    var hits by remember { mutableStateOf<List<ReleaseHit>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<ReleaseHit?>(null) }

    LaunchedEffect(run) {
        if (run == 0 || query.isBlank()) return@LaunchedEffect
        searching = true
        try {
            hits = api.searchReleases(query.trim())
            error = null
        } catch (e: ApiException) {
            error = e.message
        } finally {
            searching = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("Release suchen", style = MaterialTheme.typography.titleLarge)
            Text(
                "${fileIds.size} Datei(en) werden dem gewählten Release zugewiesen.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true,
                label = { Text("Album und Künstler") },
                trailingIcon = {
                    if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = { run++ }) { Icon(Icons.Default.Search, "Suchen") }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { run++ }),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            val list = hits
            if (list != null && list.isEmpty()) item { Text("Nichts gefunden.", Modifier.padding(16.dp)) }
            items(list.orEmpty(), key = { it.releaseId }) { hit ->
                Row(
                    Modifier.fillMaxWidth().clickable { chosen = hit }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(hit.coverUrl, Modifier.size(56.dp))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(hit.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(hit.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(hit.date, hit.country, hit.type, hit.formats.joinToString(", ").ifEmpty { null }, hit.trackCount?.let { "$it Titel" })
                                .joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    chosen?.let { hit ->
        Confirm(
            "Release zuweisen", "${fileIds.size} Datei(en) mit „${hit.title}“${hit.date?.let { " ($it)" } ?: ""} einsortieren?", "Zuweisen",
            { chosen = null },
        ) {
            chosen = null
            onAssign(hit.releaseId)
        }
    }
}
