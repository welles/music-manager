package dev.welles.musicmanager.feature.library

import dev.welles.musicmanager.core.ui.ArtistLine
import dev.welles.musicmanager.core.ui.AvatarArtist
import dev.welles.musicmanager.core.ui.OfflineMark
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.Album
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.player.PlayerConnection
import dev.welles.musicmanager.feature.player.ui.ReportDialog
import dev.welles.musicmanager.feature.player.ui.reportWithUndo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the library screens need to play songs and to move around. */
class LibraryContext(
    val api: MusicManagerApi,
    val player: PlayerConnection,
    val openAlbum: (String) -> Unit,
    val openArtist: (String) -> Unit,
    val openPlaylist: (String) -> Unit,
    /** The songs kept on the phone ([OfflineScreen]). */
    val openOffline: () -> Unit,
    val snackbar: SnackbarHostState,
    /** Lives with the main screen: a report from a row keeps its "Rückgängig" when the row scrolls away. */
    val scope: CoroutineScope,
) {
    fun cover(coverId: String?, size: Int) = api.coverUrlOrNull(coverId, size)

    /** The pictures of a song's artists, for [ArtistLine]. */
    fun avatars(song: Song) = song.artists.map { AvatarArtist(cover(it.id, AVATAR_PX), it.name) }

    /** The album artist's picture, for [ArtistLine]. */
    fun avatars(album: Album) = listOfNotNull(album.artistId?.let { AvatarArtist(cover(it, AVATAR_PX), album.artist) })
}

/** Artist pictures are small: a thumbnail that is sharp on dense screens. */
private const val AVATAR_PX = 96

/**
 * A song in a list: a tap plays the list from here. [number] shows the track number instead of the cover (albums).
 * The menu queues it or goes to its album or artist.
 */
@Composable
fun SongRow(song: Song, context: LibraryContext, onClick: () -> Unit, number: Int? = null, playing: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    val favorites by context.player.favorites.collectAsStateWithLifecycle()
    val offline by context.player.offline.songs.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (number != null) {
            Text(number.toString(), Modifier.width(32.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        } else {
            Cover(context.cover(song.coverId, 120), Modifier.size(44.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal)
            ArtistLine(context.avatars(song), "${song.artist} · ${formatDuration(song.duration.toLong())}")
        }
        if (song.id in offline) OfflineMark()
        if (favorites[song.id] ?: song.starred) {
            Icon(Icons.Default.Favorite, "Favorit", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Mehr") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Als Nächstes abspielen") }, { menu = false; context.player.playNext(listOf(song)) })
                DropdownMenuItem({ Text("Zur Warteschlange") }, { menu = false; context.player.addToQueue(listOf(song)) })
                DropdownMenuItem({ Text("Zum Album") }, { menu = false; context.openAlbum(song.albumId) })
                song.artists.firstOrNull()?.let { a ->
                    DropdownMenuItem({ Text("Zu ${a.name}") }, { menu = false; context.openArtist(a.id) })
                }
                DropdownMenuItem({ Text("Melden …") }, { menu = false; report = true })
            }
        }
        if (report) {
            ReportDialog(song, onDismiss = { report = false }) { note ->
                report = false
                context.scope.launch { reportWithUndo(context.player.actions, song, note, context.snackbar) }
            }
        }
    }
}

/** An album in a grid: cover, name, artist and year. */
@Composable
fun AlbumCard(album: Album, context: LibraryContext, showArtist: Boolean = true) {
    Column(Modifier.clickable { context.openAlbum(album.id) }.padding(8.dp)) {
        Cover(context.cover(album.coverId, 400), Modifier.fillMaxWidth().aspectRatio(1f))
        Text(album.name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        ArtistLine(
            if (showArtist) context.avatars(album) else emptyList(),
            listOfNotNull(album.artist.takeIf { showArtist }, album.year?.toString()).joinToString(" · "),
        )
    }
}
