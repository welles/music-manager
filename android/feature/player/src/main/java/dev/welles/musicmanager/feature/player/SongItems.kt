package dev.welles.musicmanager.feature.player

import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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

    /** `androidx.car.app.mediaextensions.MetadataExtras`: the subtitle and description link to these browse nodes. */
    const val SUBTITLE_LINK = "androidx.car.app.mediaextensions.KEY_SUBTITLE_LINK_MEDIA_ID"
    const val DESCRIPTION_LINK = "androidx.car.app.mediaextensions.KEY_DESCRIPTION_LINK_MEDIA_ID"

    fun uri(songId: String): Uri = "$SCHEME://song/$songId".toUri()

    fun songId(uri: Uri): String? = if (uri.scheme == SCHEME && uri.host == SONG) uri.lastPathSegment else null

    fun mediaItem(song: Song): MediaItem {
        val extras = Bundle().apply {
            putString(SONG, json.encodeToString(song))
            // Android Auto: the artist and album under the title in "now playing" open that artist or album.
            song.artists.firstOrNull()?.let { putString(SUBTITLE_LINK, LibraryTree.artistId(it.id)) }
            if (song.albumId.isNotBlank()) putString(DESCRIPTION_LINK, LibraryTree.albumId(song.albumId))
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            // The links need these two set explicitly.
            .setSubtitle(song.artist)
            .setDescription(song.album)
            .setAlbumTitle(song.album)
            .setAlbumArtist(song.albumArtist)
            .setTrackNumber(song.track)
            .setDiscNumber(song.disc)
            .setReleaseYear(song.year)
            .setGenre(song.genres.firstOrNull())
            .setDurationMs(song.duration * 1000L)
            // Through the cover provider: the car and the system cannot send the app's keys themselves.
            .setArtworkUri(CoverProvider.uri(song.coverId, COVER_SIZE))
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(extras)
            .build()
        return MediaItem.Builder().setMediaId(song.id).setUri(uri(song.id)).setMediaMetadata(metadata).build()
    }

    /** Decoded songs by their JSON: the queue is read often (each change, each save) and can hold thousands. */
    private val cache = LruCache<String, Song>(10_000)

    /** The song of an item made by [mediaItem]. */
    fun song(item: MediaItem?): Song? {
        val text = item?.mediaMetadata?.extras?.getString(SONG) ?: return null
        cache.get(text)?.let { return it }
        return runCatching { json.decodeFromString<Song>(text) }.getOrNull()?.also { cache.put(text, it) }
    }

    /** Items from a controller arrive without their URI (it is not sent over); the ID is enough to rebuild it. */
    fun withUri(item: MediaItem): MediaItem = item.buildUpon().setUri(uri(item.mediaId)).build()
}
