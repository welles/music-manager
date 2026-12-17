package dev.welles.musicmanager.feature.player

import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlayerTransferState
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.MediaQueueItem
import dev.welles.musicmanager.core.api.CastLinks
import dev.welles.musicmanager.core.api.MusicManagerApi
import okhttp3.HttpUrl

/** Whether [player] plays on a Cast device (a speaker) rather than on the phone. */
fun isRemote(player: Player): Boolean = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE

/**
 * Songs for a Cast device: the speaker loads them itself, so each item gets the signed `/cast` URL of its song and
 * cover ([CastLinks]) instead of the app's placeholder URI and cover provider. The receiver hands the items back with
 * those URLs; Media3 keeps the app's own items by their content ID (the song ID), so the queue keeps its songs.
 *
 * @param castBase where the speaker reaches the server (the server's `castUrl`), null = the app's own address.
 */
@OptIn(UnstableApi::class)
internal class CastItemConverter(private val api: MusicManagerApi, private val castBase: () -> HttpUrl?) : MediaItemConverter {
    private val default = DefaultMediaItemConverter()

    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val song = SongItems.song(mediaItem) ?: return default.toMediaQueueItem(mediaItem)
        val expires = System.currentTimeMillis() / 1000 + CastLinks.VALIDITY_SECONDS
        val base = castBase()
        val item = try {
            mediaItem.buildUpon()
                .setUri(api.castStreamUrl(song.id, base, expires).toString().toUri())
                .setMimeType(mimeType(song.suffix))
                .setMediaMetadata(
                    mediaItem.mediaMetadata.buildUpon()
                        .setArtworkUri(song.coverId?.let { api.castCoverUrl(it, COVER_SIZE, base, expires).toString().toUri() })
                        // Extras do not go to the speaker (and the song's JSON would only bloat the message).
                        .setExtras(null)
                        .build(),
                )
                .build()
        } catch (e: Exception) {
            // No server set up: the speaker reports the song as unplayable instead of the app crashing.
            Log.w(TAG, "No cast URL for ${song.id}: ${e.message}")
            mediaItem
        }
        return default.toMediaQueueItem(item)
    }

    /** Only for items Media3 did not keep (another sender's queue): the song ID is all that is known then. */
    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
        val item = default.toMediaItem(mediaQueueItem)
        return if (item.mediaId.startsWith("tr-")) item.buildUpon().setUri(SongItems.uri(item.mediaId)).build() else item
    }

    companion object {
        private const val TAG = "CastItemConverter"
        /** The speaker's screen (Nest Hub, TV) shows the cover large; a speaker without one ignores it. */
        const val COVER_SIZE = 600

        /** The library is AAC in M4A; other suffixes in case a file was kept as it came. */
        fun mimeType(suffix: String): String = when (suffix.lowercase()) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "opus", "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> "audio/mp4"
        }
    }
}

/**
 * Moves the queue between the phone and the speaker. The Cast player cannot shuffle (Media3 ignores the switch there),
 * so a shuffled queue goes over in the order it would have played: the speaker then plays the same songs in the same
 * order, without the switch. Items without an app URI (handed back by the receiver) get it again.
 */
@OptIn(UnstableApi::class)
internal class QueueTransfer : CastPlayer.TransferCallback {
    override fun transferState(sourcePlayer: Player, targetPlayer: Player) {
        val state = PlayerTransferState.fromPlayer(sourcePlayer)
        val (ordered, index) = if (state.shuffleModeEnabled && !isRemote(sourcePlayer)) {
            playOrder(sourcePlayer, state.mediaItems, state.currentMediaItemIndex)
        } else {
            state.mediaItems to state.currentMediaItemIndex
        }
        // Only what can be played (as Media3's default does); the current song keeps its place among them.
        val items = ordered.map(::withAppUri)
        val playable = items.filter { it.localConfiguration != null }
        val currentItem = items.getOrNull(index)
        val newIndex = when {
            playable.isEmpty() -> C.INDEX_UNSET
            currentItem != null && currentItem in playable -> playable.indexOf(currentItem)
            else -> items.take(index.coerceAtLeast(0)).count { it in playable }.coerceAtMost(playable.lastIndex)
        }
        state.buildUpon()
            .setMediaItems(playable)
            .setCurrentMediaItemIndex(newIndex)
            .apply { if (currentItem == null || currentItem !in playable) setCurrentPosition(0) }
            // On the speaker the order is already shuffled; back on the phone it stays as it played there.
            .setShuffleModeEnabled(false)
            .build()
            .setToPlayer(targetPlayer)
    }

    private fun withAppUri(item: MediaItem): MediaItem {
        val uri = item.localConfiguration?.uri
        if (uri != null && SongItems.songId(uri) != null) return item
        return if (item.mediaId.startsWith("tr-")) item.buildUpon().setUri(SongItems.uri(item.mediaId)).build() else item
    }

    companion object {
        /** [items] in the order the source plays them (its shuffle order), and where the current one is in it. */
        fun playOrder(source: Player, items: List<MediaItem>, current: Int): Pair<List<MediaItem>, Int> {
            val timeline = source.currentTimeline
            if (timeline.windowCount != items.size || items.isEmpty()) return items to current
            val order = mutableListOf<Int>()
            var i = timeline.getFirstWindowIndex(true)
            while (i != C.INDEX_UNSET && order.size < items.size) {
                order += i
                i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
            }
            if (order.size != items.size) return items to current
            return order.map(items::get) to order.indexOf(current).coerceAtLeast(0)
        }
    }
}
