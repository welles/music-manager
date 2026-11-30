package dev.welles.musicmanager.feature.player

import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Song
import kotlinx.serialization.json.Json

/**
 * Songs as Media3 items. The URI is a placeholder (`musicmanager://song/<id>`) that the service turns into the stream
 * URL only when it loads the song: Wi-Fi or mobile data decides the quality then, not when the queue was made.
 * The song itself rides along in the extras, so the queue can be saved and shown without asking the server again.
 */
object SongItems {
    const val SCHEME = "musicmanager"
    private const val SONG = "song"
    private const val COVER_SIZE = 600
    private val json = Json { ignoreUnknownKeys = true }

    fun uri(songId: String): Uri = "$SCHEME://song/$songId".toUri()

    fun songId(uri: Uri): String? = if (uri.scheme == SCHEME && uri.host == SONG) uri.lastPathSegment else null

    fun mediaItem(song: Song, api: MusicManagerApi): MediaItem {
        val extras = Bundle().apply { putString(SONG, json.encodeToString(song)) }
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .setAlbumArtist(song.albumArtist)
            .setTrackNumber(song.track)
            .setDiscNumber(song.disc)
            .setReleaseYear(song.year)
            .setGenre(song.genres.firstOrNull())
            .setDurationMs(song.duration * 1000L)
            .setArtworkUri(song.coverId?.let { runCatching { api.coverUrl(it, COVER_SIZE).toString().toUri() }.getOrNull() })
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .build()
        return MediaItem.Builder().setMediaId(song.id).setUri(uri(song.id)).setMediaMetadata(metadata).build()
    }

    /** The song of an item made by [mediaItem]. */
    fun song(item: MediaItem?): Song? =
        item?.mediaMetadata?.extras?.getString(SONG)?.let { runCatching { json.decodeFromString<Song>(it) }.getOrNull() }

    /** Items from a controller arrive without their URI (it is not sent over); the ID is enough to rebuild it. */
    fun withUri(item: MediaItem): MediaItem = item.buildUpon().setUri(uri(item.mediaId)).build()
}
