package dev.welles.musicmanager.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.player.CachedSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The songs kept on the phone, as a playlist of the app's own: they play without the server (no internet, a dead
 * zone). With the room they take (covers included), and buttons to remove one or all. Works without the server:
 * everything shown comes from the phone, the covers too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineScreen(context: LibraryContext, onBack: () -> Unit) {
    val cache = context.player.offline
    val index by cache.songs.collectAsStateWithLifecycle()
    val coverBytes by cache.coverBytes.collectAsStateWithLifecycle()
    // Most recently played first: what is listened to now is at the top.
    val entries = index.values.sortedByDescending { it.lastPlayed }
    val songs = entries.map { it.song }
    var confirmAll by remember { mutableStateOf(false) }
    fun remove(ids: Collection<String>) = context.scope.launch { withContext(Dispatchers.IO) { cache.remove(ids) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline verfügbar") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                actions = {
                    if (entries.isNotEmpty()) IconButton(onClick = { confirmAll = true }) { Icon(Icons.Default.DeleteSweep, "Alle entfernen") }
                },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OfflineCover(Modifier.size(160.dp))
                    Text(
                        "${entries.size} Titel · ${formatDuration(songs.sumOf { it.duration.toLong() })} · ${formatBytes(entries.sumOf { it.bytes } + coverBytes)}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (songs.isEmpty()) {
                        Text(
                            "Noch nichts. Gespielte Lieder und die nächsten der Warteschlange bleiben auf dem Handy und erscheinen hier.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { context.player.play(songs) }) {
                                Icon(Icons.Default.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                                Text("Abspielen", Modifier.padding(start = 8.dp))
                            }
                            FilledTonalButton(onClick = { context.player.play(songs, shuffle = true) }) {
                                Icon(Icons.Default.Shuffle, null, Modifier.size(ButtonDefaults.IconSize))
                                Text("Zufällig", Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            }
            items(entries, key = { it.song.id }) { entry ->
                OfflineRow(entry, context, onClick = { context.player.play(songs, songs.indexOf(entry.song)) }, onRemove = { remove(listOf(entry.song.id)) })
            }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("Alle Offline-Lieder entfernen?") },
            text = { Text("${entries.size} Titel (${formatBytes(entries.sumOf { it.bytes })}) werden vom Handy gelöscht; sie lassen sich wieder laden.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    remove(entries.map { it.song.id })
                }) { Text("Entfernen") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun OfflineRow(entry: CachedSong, context: LibraryContext, onClick: () -> Unit, onRemove: () -> Unit) {
    val song = entry.song
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Cover(context.cover(song.coverId, 120), Modifier.size(44.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${song.artist} · ${formatBytes(entry.bytes)}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, "Vom Handy entfernen", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The picture of the offline playlist: no server cover, a mark of its own. */
@Composable
fun OfflineCover(modifier: Modifier = Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.DownloadDone, null, Modifier.fillMaxSize(0.5f), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/** "850 MB", "1,2 GB". */
fun formatBytes(bytes: Long): String =
    if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1_000_000_000.0) else "%.0f MB".format(bytes / 1_000_000.0)

/** The entry of the offline playlist above the server's playlists; shown also when the server cannot be reached. */
@Composable
fun OfflineEntry(context: LibraryContext, onOpen: () -> Unit) {
    val index by context.player.offline.songs.collectAsStateWithLifecycle()
    val coverBytes by context.player.offline.coverBytes.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        OfflineCover(Modifier.size(52.dp))
        Column(Modifier.padding(start = 16.dp)) {
            Text("Offline verfügbar", fontWeight = FontWeight.Medium)
            Text("${index.size} Titel · ${formatBytes(index.values.sumOf { it.bytes } + coverBytes)}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
