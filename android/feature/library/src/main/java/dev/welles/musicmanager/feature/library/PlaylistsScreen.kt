package dev.welles.musicmanager.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration

private val kinds = listOf("smart" to "Music Manager", "user" to "Eigene", "spotify" to "Spotify")

/** All playlists, grouped: Music Manager's own (smart), the user's, and those from Spotify. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsScreen(context: LibraryContext, actions: @Composable RowScope.() -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text("Playlists") }, actions = actions) }, contentWindowInsets = WindowInsets(0)) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
        // The phone's own playlist first, and also when the server cannot be reached.
        OfflineEntry(context, context.openOffline)
        LoadContent(rememberLoad("playlists") { context.api.playlists() }, Modifier.fillMaxSize()) { playlists ->
            LazyColumn(Modifier.fillMaxSize()) {
                for ((kind, label) in kinds) {
                    val group = playlists.filter { it.kind == kind }
                    if (group.isEmpty()) continue
                    item(key = "header-$kind") {
                        Text(label, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    items(group, key = { it.id }) { playlist ->
                        Row(Modifier.fillMaxWidth().clickable { context.openPlaylist(playlist.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Cover(context.cover(playlist.coverId, 120), Modifier.size(52.dp))
                            Column(Modifier.padding(start = 16.dp)) {
                                Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${playlist.songCount} Titel · ${formatDuration(playlist.duration.toLong())}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
