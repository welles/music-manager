package dev.welles.musicmanager.feature.admin

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.ExternalMatch
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.ui.Cover
import kotlinx.coroutines.launch

/**
 * "Spotify/Deezer suchen": a free search in Spotify or Deezer for one file (a track link works too). An added hit joins
 * the file's matches, where it can be previewed and chosen (or a filed song rebooked to it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExternalSearchSheet(
    api: MusicManagerApi, fileId: Int, initialQuery: String, alreadyAdded: Set<String>, spotifyConfigured: Boolean, onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var source by rememberSaveable { mutableStateOf(if (spotifyConfigured) "spotify" else "deezer") }
    var run by remember { mutableIntStateOf(if (initialQuery.isBlank()) 0 else 1) }
    var hits by remember { mutableStateOf<List<ExternalMatch>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    // Number of the latest search: a replaced one (its HTTP call is not interrupted) must not end the spinner of the next.
    var searchNo by remember { mutableIntStateOf(0) }
    val added = remember { mutableStateListOf<String>().apply { addAll(alreadyAdded) } }
    val adding = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(run, source) {
        if (run == 0 || query.isBlank()) return@LaunchedEffect
        val no = ++searchNo
        searching = true
        try {
            hits = api.searchExternal(fileId, source, query.trim())
            error = null
        } catch (e: ApiException) {
            hits = null
            error = e.message
        } finally {
            if (no == searchNo) searching = false
        }
    }

    fun add(hit: ExternalMatch) {
        if (hit.key in adding) return
        adding += hit.key
        scope.launch {
            try {
                added += api.addExternalMatch(fileId, hit.source, hit.key.substringAfter(':')).key
                error = null
                onAdded()
            } catch (e: ApiException) {
                error = e.message
            } finally {
                adding -= hit.key
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("Spotify/Deezer suchen", style = MaterialTheme.typography.titleLarge)
            Text(
                "Hinzugefügte Treffer erscheinen bei den Vorschlägen der Datei: dort Vorschau und Wählen.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("spotify" to "Spotify", "deezer" to "Deezer").forEach { (key, label) ->
                    FilterChip(
                        selected = source == key, onClick = { if (source != key) { source = key; hits = null } }, label = { Text(label) },
                        enabled = key != "spotify" || spotifyConfigured,
                    )
                }
            }
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true,
                label = { Text("Künstler und Titel oder Link") },
                trailingIcon = {
                    if (searching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = { run++ }) { Icon(Icons.Default.Search, "Suchen") }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { run++ }),
            )
            if (!spotifyConfigured) {
                Text(
                    "Spotify ist auf dem Server nicht eingerichtet.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            val list = hits
            if (list != null && list.isEmpty()) item { Text("Nichts gefunden.", Modifier.padding(16.dp)) }
            items(list.orEmpty(), key = { it.key }) { hit ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(hit.coverUrl, Modifier.size(56.dp))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("${hit.artist} – ${hit.title}", fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(hit.album, hit.releaseDate).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${(hit.score * 100).toInt()} % Übereinstimmung", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    when {
                        hit.key in added -> Icon(Icons.Default.Check, "Hinzugefügt", Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.primary)
                        hit.key in adding -> CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                        else -> IconButton(onClick = { add(hit) }) { Icon(Icons.Default.Add, "Hinzufügen") }
                    }
                }
            }
        }
    }
}
