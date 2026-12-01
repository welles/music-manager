package dev.welles.musicmanager.feature.library

import dev.welles.musicmanager.core.ui.ArtistLine
import dev.welles.musicmanager.core.ui.AvatarArtist
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScaffold(title: String, onBack: () -> Unit, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding -> content(Modifier.padding(padding).fillMaxSize()) }
}

/** Cover, name and the two buttons every list of songs has: play in order, or shuffled. */
@Composable
private fun Header(
    cover: String?, title: String, subtitle: String, songs: List<Song>, context: LibraryContext, shape: Shape? = null,
    avatars: List<AvatarArtist> = emptyList(),
) {
    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (shape != null) Cover(cover, Modifier.size(200.dp), shape) else Cover(cover, Modifier.size(220.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        if (avatars.isEmpty()) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            ArtistLine(avatars, subtitle, size = 20.dp, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        }
        if (songs.isNotEmpty()) {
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

private fun totalLength(songs: List<Song>) = formatDuration(songs.sumOf { it.duration.toLong() })

@Composable
private fun SongList(songs: List<Song>, context: LibraryContext, numbered: Boolean, header: @Composable () -> Unit) {
    val state by context.player.state.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize()) {
        item { header() }
        itemsIndexed(songs, key = { i, s -> "$i-${s.id}" }) { i, song ->
            val multiDisc = numbered && songs.any { (it.disc ?: 1) > 1 }
            SongRow(
                song, context, onClick = { context.player.play(songs, i) },
                number = if (numbered) song.track ?: (i + 1) else null,
                playing = state.song?.id == song.id,
            )
            if (multiDisc && i + 1 < songs.size && songs[i + 1].disc != song.disc) {
                Text("CD ${songs[i + 1].disc}", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun AlbumScreen(id: String, context: LibraryContext, onBack: () -> Unit) {
    val model = rememberLoad("album-$id") { context.api.album(id) }
    val title = (model.state.collectAsStateWithLifecycle().value as? Load.Done)?.value?.name.orEmpty()
    DetailScaffold(title, onBack) { modifier ->
        LoadContent(model, modifier) { album ->
            val songs = album.songs.orEmpty()
            SongList(songs, context, numbered = true) {
                Header(
                    context.cover(album.coverId, 600), album.name,
                    listOfNotNull(album.artist, album.year?.toString(), "${songs.size} Titel", totalLength(songs)).joinToString(" · "),
                    songs, context, avatars = context.avatars(album),
                )
            }
        }
    }
}

@Composable
fun PlaylistScreen(id: String, context: LibraryContext, onBack: () -> Unit) {
    val model = rememberLoad("playlist-$id") { context.api.playlist(id) }
    val title = (model.state.collectAsStateWithLifecycle().value as? Load.Done)?.value?.name.orEmpty()
    DetailScaffold(title, onBack) { modifier ->
        LoadContent(model, modifier) { playlist ->
            val songs = playlist.songs.orEmpty()
            SongList(songs, context, numbered = false) {
                Header(
                    context.cover(playlist.coverId, 600), playlist.name,
                    listOfNotNull(playlist.comment?.takeIf { it.isNotBlank() }, "${songs.size} Titel", totalLength(songs)).joinToString(" · "),
                    songs, context,
                )
            }
        }
    }
}

@Composable
fun ArtistScreen(id: String, context: LibraryContext, onBack: () -> Unit) {
    val model = rememberLoad("artist-$id") { context.api.artist(id) }
    val title = (model.state.collectAsStateWithLifecycle().value as? Load.Done)?.value?.name.orEmpty()
    DetailScaffold(title, onBack) { modifier ->
        LoadContent(model, modifier) { artist ->
            val albums = artist.albums.orEmpty().sortedWith(compareByDescending<dev.welles.musicmanager.core.api.Album> { it.year ?: 0 }.thenBy { it.name })
            LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(context.cover(artist.coverId, 600), Modifier.size(180.dp), CircleShape)
                        Text(artist.name, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(if (albums.size == 1) "1 Album" else "${albums.size} Alben", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(albums, key = { it.id }) { AlbumCard(it, context, showArtist = it.artist != artist.name) }
            }
        }
    }
}
