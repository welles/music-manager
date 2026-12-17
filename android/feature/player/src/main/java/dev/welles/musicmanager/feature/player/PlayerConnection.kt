package dev.welles.musicmanager.feature.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the screens show of the player. */
data class PlayerState(
    val connected: Boolean = false,
    val song: Song? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queue: List<Song> = emptyList(),
    val index: Int = C.INDEX_UNSET,
    val hasNext: Boolean = false,
    val error: String? = null,
    /** The song whose play has counted for the statistics (see [PlayRule]); compare with [song]. */
    val countedSongId: String? = null,
    /** Plays on a Cast device (a speaker) instead of the phone. */
    val remote: Boolean = false,
)

/**
 * The screens' side of the player: a [MediaController] connected to [PlaybackService] while the app is visible
 * ([connect] in onStart, [release] in onStop). Commands given before it is connected run once it is.
 */
class PlayerConnection(
    private val context: Context,
    private val api: MusicManagerApi,
    val actions: SongActions,
    /** The songs kept on the phone (for the offline mark in the lists). */
    val offline: OfflineCache,
) {
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val waiting = mutableListOf<(MediaController) -> Unit>()

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    /** Favorites changed in this run of the app (see [SongActions]). */
    val favorites: StateFlow<Map<String, Boolean>> get() = actions.favorites

    /** Current position in ms (asked for by the screens while they show it). */
    val positionMs: Long get() = controller?.currentPosition ?: 0

    val bufferedMs: Long get() = controller?.bufferedPosition ?: 0

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh(queueChanged = events.contains(Player.EVENT_TIMELINE_CHANGED))
    }

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    if (this@PlayerConnection.controller === controller) refresh(queueChanged = false)
                }

                override fun onDisconnected(controller: MediaController) {
                    // The service went away (e.g. ended): connect again on the next command.
                    if (this@PlayerConnection.controller === controller) {
                        this@PlayerConnection.controller = null
                        future = null
                        _state.update { it.copy(connected = false) }
                    }
                }
            })
            .buildAsync()
        future = f
        f.addListener({
            if (future !== f) return@addListener
            val c = runCatching { f.get() }.getOrNull()
            if (c == null) {
                // Not connected (service could not start): the next command or onStart tries again.
                future = null
                waiting.clear()
                return@addListener
            }
            controller = c
            c.addListener(listener)
            refresh()
            waiting.toList().also { waiting.clear() }.forEach { it(c) }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        waiting.clear()
        controller?.removeListener(listener)
        future?.let(MediaController::releaseFuture)
        future = null
        controller = null
        _state.update { it.copy(connected = false) }
    }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let(action) ?: run {
            waiting += action
            connect()
        }
    }

    /** Replaces the queue with [songs] and plays from [startIndex]; [shuffle] plays them in random order. */
    fun play(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        val items = songs.map { SongItems.mediaItem(it) }
        withController { c ->
            if (shuffle && isRemote(c)) {
                // A speaker cannot shuffle (see QueueTransfer): the songs go there in random order instead.
                c.setMediaItems(items.shuffled(), 0, 0)
                c.prepare()
                c.play()
                return@withController
            }
            c.shuffleModeEnabled = shuffle
            // Shuffled: from the first song of the player's random order. A random index would start in the middle
            // of that order, and only the rest of it would play.
            if (shuffle) c.setMediaItems(items, /* resetPosition = */ true) else c.setMediaItems(items, startIndex.coerceIn(songs.indices), 0)
            c.prepare()
            c.play()
        }
    }

    /** Puts [songs] right after the current song. */
    fun playNext(songs: List<Song>) = withController { c ->
        if (c.mediaItemCount == 0) return@withController play(songs)
        c.addMediaItems(c.currentMediaItemIndex + 1, songs.map { SongItems.mediaItem(it) })
    }

    fun addToQueue(songs: List<Song>) = withController { c ->
        if (c.mediaItemCount == 0) return@withController play(songs)
        c.addMediaItems(songs.map { SongItems.mediaItem(it) })
    }

    fun togglePlay() = withController { c ->
        if (c.isPlaying) c.pause()
        else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
            c.play()
        }
    }

    /** Stops the music, e.g. while a file is listened to on the review pages. */
    fun pause() {
        controller?.pause()
    }

    fun next() = withController { it.seekToNext() }

    /** Back to the start of the song, or to the previous one in its first seconds (as usual in players). */
    fun previous() = withController { it.seekToPrevious() }

    fun seekTo(ms: Long) = withController { it.seekTo(ms) }

    fun skipTo(index: Int) = withController { c ->
        c.seekToDefaultPosition(index)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun removeAt(index: Int) = withController { it.removeMediaItem(index) }

    fun moveItem(from: Int, to: Int) = withController { it.moveMediaItem(from, to) }

    /**
     * On the phone a switch. On a speaker the Cast player cannot shuffle: the songs after the current one are put in
     * random order once instead (the switch stays off there).
     */
    fun toggleShuffle() = withController { c ->
        if (!isRemote(c)) {
            c.shuffleModeEnabled = !c.shuffleModeEnabled
            return@withController
        }
        val from = c.currentMediaItemIndex + 1
        if (from <= 0 || c.mediaItemCount - from < 2) return@withController
        c.replaceMediaItems(from, c.mediaItemCount, (from until c.mediaItemCount).map(c::getMediaItemAt).shuffled())
    }

    /** Off → whole queue → this song → off. */
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun isFavorite(song: Song): Boolean = actions.isFavorite(song)

    /** Sets or removes the favorite on the server; on failure the heart goes back and the message is returned. */
    suspend fun setFavorite(song: Song, starred: Boolean): String? = actions.setFavorite(song, starred)

    /** Counts the play of [songId] by hand, as if it had been listened to long enough ([PlayRule]), if it still plays. */
    fun markPlayed(songId: String) {
        controller?.sendCustomCommand(SessionCommand(ACTION_COUNTED, Bundle.EMPTY), Bundle().apply { putString(EXTRA_COUNT_SONG, songId) })
    }

    /** The songs of the queue, read again only when it changes (it can hold thousands). */
    private var queue: List<Song> = emptyList()

    private fun refresh(queueChanged: Boolean = true) {
        val c = controller ?: return
        if (queueChanged) queue = (0 until c.mediaItemCount).mapNotNull { SongItems.song(c.getMediaItemAt(it)) }
        _state.value = PlayerState(
            connected = true,
            song = SongItems.song(c.currentMediaItem),
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            durationMs = c.duration.takeIf { it != C.TIME_UNSET } ?: ((SongItems.song(c.currentMediaItem)?.duration ?: 0) * 1000L),
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
            queue = queue,
            index = c.currentMediaItemIndex,
            hasNext = c.hasNextMediaItem(),
            error = c.playerError?.let { "Wiedergabe fehlgeschlagen: ${it.cause?.message ?: it.errorCodeName}" },
            countedSongId = c.sessionExtras.getString(EXTRA_COUNTED_SONG),
            remote = isRemote(c),
        )
    }
}
