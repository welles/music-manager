package dev.welles.musicmanager.feature.player.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import dev.welles.musicmanager.core.ui.ArtistLine
import dev.welles.musicmanager.core.ui.OfflineMark
import dev.welles.musicmanager.feature.player.PlayerSettings
import dev.welles.musicmanager.feature.player.ReplayGain
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.core.ui.Cover
import dev.welles.musicmanager.core.ui.formatDuration
import dev.welles.musicmanager.feature.player.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The player in full: cover, song, position and the usual controls, the report button, the favorite heart and the queue. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    connection: PlayerConnection,
    api: MusicManagerApi,
    snackbar: SnackbarHostState,
    onClose: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    /** Outlives this screen: reports and their "Rückgängig" go on when the player is closed. */
    actionScope: CoroutineScope,
    playerSettings: Flow<PlayerSettings>,
) {
    // Null until read: the badge would otherwise show the defaults for a moment.
    val settings by remember(playerSettings) { playerSettings.map<PlayerSettings, PlayerSettings?> { it } }.collectAsStateWithLifecycle(null)
    val state by connection.state.collectAsStateWithLifecycle()
    val favorites by connection.favorites.collectAsStateWithLifecycle()
    val offline by connection.offline.songs.collectAsStateWithLifecycle()
    val song = state.song
    LaunchedEffect(song == null) { if (song == null) onClose() }
    if (song == null) return
    val position = rememberPosition(connection, state.isPlaying)
    var dragging by remember { mutableStateOf<Float?>(null) }
    var showQueue by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val starred = favorites[song.id] ?: song.starred

    // A surface of its own: the player lies over the app's scaffold, and only a surface gives the text its colour
    // (otherwise it falls back to black, unreadable in dark mode).
    // Swiping down closes the player, like the usual players: it follows the finger, and once it is pulled far enough
    // or flung down it closes; otherwise (or flung up) it springs back. The offset is updated right in the drag
    // callback, so the spring-back can never be overtaken by a late drag step.
    var offset by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(1) }
    val closeVelocity = with(LocalDensity.current) { CLOSE_VELOCITY.toPx() }
    val dragState = rememberDraggableState { delta -> offset = (offset + delta).coerceAtLeast(0f) }
    Surface(
        Modifier.fillMaxSize()
            .onSizeChanged { height = it.height }
            .offset { IntOffset(0, offset.roundToInt()) }
            .draggable(
                dragState,
                Orientation.Vertical,
                onDragStopped = { velocity ->
                    val close = velocity > closeVelocity || (offset > height * CLOSE_FRACTION && velocity >= 0f)
                    if (close) onClose() else animate(offset, 0f) { value, _ -> offset = value }
                },
            ),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Schließen") }
                Spacer(Modifier.weight(1f))
                CastButton()
                IconButton(onClick = { showQueue = true }) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Warteschlange") }
            }
            // The cover gets the height the rest leaves over: at full width it would squash the controls on wide or short
            // screens (foldables, large display size).
            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                Cover(
                    api.coverUrlOrNull(song.coverId, 1000),
                    Modifier.widthIn(max = 480.dp).aspectRatio(1f),
                    shape = MaterialTheme.shapes.large,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(song.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    ArtistLine(
                        avatars(song, api), song.artist, size = 24.dp, style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 2.dp)
                            .clickable(enabled = song.artists.isNotEmpty()) { onOpenArtist(song.artists.first().id) },
                    )
                    Text(
                        listOfNotNull(song.album, song.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onOpenAlbum(song.albumId) },
                    )
                }
                if (song.id in offline) OfflineMark()
                PlayCountedMark(state.countedSongId == song.id, onCount = { connection.markPlayed(song.id) })
                ReportButton(song, connection.actions, snackbar, actionScope)
                IconButton(onClick = {
                    scope.launch { connection.setFavorite(song, !starred)?.let { snackbar.showSnackbar(it) } }
                }) {
                    Icon(
                        if (starred) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        if (starred) "Aus Favoriten entfernen" else "Zu Favoriten",
                        tint = if (starred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val duration = state.durationMs.coerceAtLeast(1)
            Slider(
                value = dragging ?: (position.longValue.toFloat() / duration).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let {
                        val ms = (it * duration).toLong()
                        connection.seekTo(ms)
                        position.longValue = ms
                    }
                    dragging = null
                },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            )
            Row(Modifier.fillMaxWidth()) {
                val shown = dragging?.let { (it * duration).toLong() } ?: position.longValue
                Text(formatDuration(shown / 1000), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                Text(formatDuration(state.durationMs / 1000), style = MaterialTheme.typography.labelMedium)
            }
            Box(Modifier.heightIn(min = 28.dp), contentAlignment = Alignment.Center) {
                // On a speaker ReplayGain does not apply: the speaker's own volume counts there.
                if (state.remote) CastTarget(remote = true)
                else settings?.let { ReplayGainBadge(ReplayGain.status(song.replayGain?.trackGain, song.replayGain?.trackPeak, it)) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = connection::toggleShuffle) {
                    Icon(Icons.Default.Shuffle, "Zufallswiedergabe", tint = toggled(state.shuffle))
                }
                IconButton(onClick = connection::previous, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Default.SkipPrevious, "Vorheriger Titel", Modifier.size(36.dp))
                }
                FilledIconButton(onClick = connection::togglePlay, modifier = Modifier.size(72.dp),
                    colors = IconButtonDefaults.filledIconButtonColors()) {
                    Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (state.isPlaying) "Pause" else "Abspielen",
                        Modifier.size(40.dp))
                }
                IconButton(onClick = connection::next, enabled = state.hasNext, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Default.SkipNext, "Nächster Titel", Modifier.size(36.dp))
                }
                IconButton(onClick = connection::cycleRepeat) {
                    Icon(
                        if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        when (state.repeatMode) {
                            Player.REPEAT_MODE_ALL -> "Wiederholen: alle"
                            Player.REPEAT_MODE_ONE -> "Wiederholen: dieser Titel"
                            else -> "Wiederholen: aus"
                        },
                        tint = toggled(state.repeatMode != Player.REPEAT_MODE_OFF),
                    )
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (showQueue) {
        ModalBottomSheet(onDismissRequest = { showQueue = false }) {
            QueueList(state.queue, state.index, api, offline.keys, onPlay = connection::skipTo, onRemove = connection::removeAt)
        }
    }
}

/** Pulled down this far (of the screen height), the player closes when let go. */
private const val CLOSE_FRACTION = 0.25f

/** A downward fling this fast closes it from anywhere (per second). */
private val CLOSE_VELOCITY = 1000.dp

@Composable
private fun toggled(on: Boolean) = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun QueueList(
    queue: List<Song>, current: Int, api: MusicManagerApi, offline: Set<String>, onPlay: (Int) -> Unit, onRemove: (Int) -> Unit,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
    Text("Warteschlange · ${queue.size} Titel", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        itemsIndexed(queue, key = { i, s -> "$i-${s.id}" }) { i, s ->
            val isCurrent = i == current
            Row(
                Modifier.fillMaxWidth().clickable { onPlay(i) }
                    .background(if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                    .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(api.coverUrlOrNull(s.coverId, 120), Modifier.size(40.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal)
                    ArtistLine(avatars(s, api), s.artist)
                }
                if (s.id in offline) OfflineMark()
                Box {
                    if (!isCurrent) IconButton(onClick = { onRemove(i) }) { Icon(Icons.Default.Close, "Aus der Warteschlange entfernen") }
                }
            }
        }
    }
}

/**
 * Whether this play has counted for the statistics yet (an hourglass: not yet; a filled check circle: counted): once half the song (at
 * most four minutes) was listened to, see [dev.welles.musicmanager.feature.player.PlayRule]. A tap on the hourglass
 * counts it right away.
 */
@Composable
private fun PlayCountedMark(counted: Boolean, onCount: () -> Unit) {
    Icon(
        if (counted) Icons.Default.CheckCircle else Icons.Outlined.HourglassEmpty,
        if (counted) "Als Play gezählt" else "Noch nicht als Play gezählt",
        // A full touch target: the report button is right beside it, and a counted play cannot be taken back.
        Modifier.minimumInteractiveComponentSize().clip(CircleShape)
            .clickable(enabled = !counted, onClickLabel = "Als Play zählen", role = Role.Button, onClick = onCount)
            .padding(6.dp).size(16.dp),
        tint = if (counted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
    )
}
