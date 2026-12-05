package dev.welles.musicmanager.feature.player

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import dev.welles.musicmanager.core.api.Album
import dev.welles.musicmanager.core.api.AlbumSort
import dev.welles.musicmanager.core.api.Artist
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Playlist
import dev.welles.musicmanager.core.api.Song

/**
 * What Android Auto (and any other media browser) can browse: four tabs (playlists, recently played, albums, artists),
 * their folders and songs, and the search. A song in a folder has the ID `<folder>|<song>`, so a tap plays the whole
 * folder from that song.
 */
class LibraryTree(
    private val api: MusicManagerApi,
    private val packageName: String,
    /** The songs kept on the phone, most recently played first: a folder that plays without the server. */
    private val offlineSongs: () -> List<Song> = { emptyList() },
    /** Whether the song is on the phone: the car marks it in the lists. */
    private val isOffline: (songId: String) -> Boolean = { false },
) {
    /** The tabs of the car; Android Auto shows at most four. */
    fun tabs(): List<MediaItem> = listOf(
        folder(PLAYLISTS, "Playlists", style = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM),
        folder(RECENT, "Zuletzt gehört", style = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM),
        folder(ALBUMS, "Alben", style = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM),
        folder(ARTISTS, "Künstler", style = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM),
    )

    /** The children of [parentId], one page of them. */
    suspend fun children(parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val (kind, id) = split(parentId)
        return when (kind) {
            ROOT -> tabs()
            // The offline folder first, and also when the server cannot be reached (no internet in the car).
            // A dead zone (connected, no data) must not hold it up for the whole network timeout.
            PLAYLISTS -> (listOf(offlineItem()) + serverPlaylists()).page(page, pageSize)
            RECENT -> api.albums(AlbumSort.Recent, 0, RECENT_COUNT).map(::albumItem).page(page, pageSize)
            ALBUMS -> albums(page, pageSize).map(::albumItem)
            ARTISTS -> api.artists().map(::artistItem).page(page, pageSize)
            ARTIST -> withPlayRows(parentId, artistAlbums(id!!).map(::albumItem)).page(page, pageSize)
            PLAYLIST, ALBUM, OFFLINE -> withPlayRows(parentId, songs(parentId).map { songItem(parentId, it) }).page(page, pageSize)
            else -> emptyList()
        }
    }

    /** Albums A–Z; the server gives at most [SERVER_PAGE] per call, so an unlimited page is fetched in parts. */
    private suspend fun albums(page: Int, pageSize: Int): List<Album> {
        if (pageSize in 1..SERVER_PAGE) return api.albums(AlbumSort.Alphabetical, page * pageSize, pageSize)
        val all = mutableListOf<Album>()
        while (true) {
            val part = api.albums(AlbumSort.Alphabetical, all.size, SERVER_PAGE)
            all += part
            if (part.size < SERVER_PAGE) break
        }
        return all.page(page, pageSize)
    }

    private suspend fun artistAlbums(artistId: String): List<Album> =
        api.artist(artistId).albums.orEmpty().sortedByDescending { it.year ?: 0 }

    /** The play rows above the entries of a folder; an empty folder has nothing to play. */
    private fun withPlayRows(folder: String, entries: List<MediaItem>) = if (entries.isEmpty()) entries else playRows(folder) + entries

    /** "Alle abspielen" and "Zufällig abspielen" at the top of a folder. */
    private fun playRows(folder: String): List<MediaItem> = listOf(
        playRow("$PLAY_ALL:$folder", "Alle abspielen", R.drawable.action_play),
        playRow("$SHUFFLE_ALL:$folder", "Zufällig abspielen", R.drawable.action_shuffle),
    )

    private fun playRow(id: String, title: String, icon: Int) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtworkUri(resourceUri(packageName, icon))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build(),
        )
        .build()

    /**
     * The songs an ID stands for, for the buttons of an entry: a song of a folder is that song, an album, playlist or
     * search its songs, an artist the songs of all its albums (newest first).
     */
    suspend fun songsOf(mediaId: String): List<Song> {
        songInFolder(mediaId)?.let { (folder, songId) -> return listOf(song(folder, songId)) }
        val (kind, id) = split(mediaId)
        return when (kind) {
            ARTIST -> artistAlbums(id!!).flatMap { api.album(it.id).songs.orEmpty() }
            else -> songs(mediaId)
        }
    }

    /** The songs of a folder that holds songs (playlist, album, search result). */
    suspend fun songs(folderId: String): List<Song> {
        val (kind, id) = split(folderId)
        return when (kind) {
            PLAYLIST -> api.playlist(id!!).songs.orEmpty()
            OFFLINE -> offlineSongs()
            ALBUM -> api.album(id!!).songs.orEmpty()
            SEARCH -> api.search(id!!, SEARCH_COUNT).songs
            else -> emptyList()
        }
    }

    /** One item, for a browser that asks for it by ID. */
    suspend fun item(mediaId: String): MediaItem? {
        songInFolder(mediaId)?.let { (folder, songId) -> return songItem(folder, song(folder, songId)) }
        val (kind, id) = split(mediaId)
        return when (kind) {
            ROOT -> root()
            PLAYLISTS, RECENT, ALBUMS, ARTISTS -> tabs().first { it.mediaId == kind }
            PLAY_ALL, SHUFFLE_ALL -> playRows(id!!).first { it.mediaId == mediaId }
            PLAYLIST -> playlistItem(api.playlist(id!!))
            OFFLINE -> offlineItem()
            ALBUM -> albumItem(api.album(id!!))
            ARTIST -> artistItem(api.artist(id!!))
            else -> null
        }
    }

    /** Search results for the car's search screen: songs first, then albums and artists. */
    suspend fun search(query: String): List<MediaItem> {
        val result = api.search(query, SEARCH_COUNT)
        val folder = "$SEARCH:$query"
        return result.songs.map { songItem(folder, it) } + result.albums.map(::albumItem) + result.artists.map(::artistItem)
    }

    /**
     * Songs for a voice request ("Hey Google, spiele … in Music Manager"): an artist or album of exactly that name, a
     * playlist of that name ("Roadtrip", "meine Favoriten"; the favorite songs also by their usual names), else the
     * matching songs, else the best album, else the best artist's albums. A request that says "Playlist" or names the
     * favorites prefers the playlist. Without a query (just "play music"): recently played albums.
     */
    suspend fun playFromSearch(query: String): List<Song> {
        if (query.isBlank()) {
            return api.albums(AlbumSort.Recent, 0, 5).flatMap { api.album(it.id).songs.orEmpty() }
        }
        // Both at once: in a dead zone the wait is the longer of the two, not both.
        val (playlists, result) = coroutineScope {
            val lists = async { playlistsOrEmpty() }
            val found = api.search(query, SEARCH_COUNT)
            lists.await() to found
        }
        val wanted = spoken(query)
        // A playlist of its own name first: one the user called "Lieblingslieder" is that one, not the favorites.
        val named = playlists.firstOrNull { wanted.isNotEmpty() && spoken(it.name) == wanted }
        val favorites = playlists.firstOrNull { it.id == FAVORITES }?.takeIf { wanted in FAVORITE_WORDS }
        val candidates = listOfNotNull(named, favorites).distinct()
        // Each asked for once: an empty one (or one that cannot be had) leaves it to the next, then to the search.
        var tried = false
        suspend fun fromPlaylists(): List<Song>? {
            if (tried) return null
            tried = true
            for (p in candidates) songsOf(p)?.let { return it }
            return null
        }
        if (favorites != null || PLAYLIST_WORD.containsMatchIn(query.lowercase(Locale.GERMAN))) fromPlaylists()?.let { return it }
        // A name that matches an artist or album exactly means that one, not songs that happen to contain the words.
        result.artists.firstOrNull { it.name.equals(query, ignoreCase = true) }?.let { return artistSongs(it) }
        result.albums.firstOrNull { it.name.equals(query, ignoreCase = true) }?.let { return api.album(it.id).songs.orEmpty() }
        fromPlaylists()?.let { return it }
        if (result.songs.isNotEmpty()) return result.songs
        result.albums.firstOrNull()?.let { return api.album(it.id).songs.orEmpty() }
        return result.artists.firstOrNull()?.let { artistSongs(it) }.orEmpty()
    }

    /** The playlists, for a voice request; none when they cannot be had (the search still works then). */
    private suspend fun playlistsOrEmpty(): List<Playlist> = runCatching { api.playlists(PLAYLISTS_TIMEOUT_MS) }
        .getOrElse { if (it is CancellationException) throw it else emptyList() }

    /** The songs of [playlist] for a voice request; null when it is empty or cannot be had (the search decides then). */
    private suspend fun songsOf(playlist: Playlist): List<Song>? = runCatching { api.playlist(playlist.id).songs.orEmpty() }
        .getOrElse { if (it is CancellationException) throw it else null }
        ?.takeIf { it.isNotEmpty() }

    private suspend fun artistSongs(artist: Artist): List<Song> =
        api.artist(artist.id).albums.orEmpty().sortedByDescending { it.year ?: 0 }.take(ARTIST_ALBUMS).flatMap { api.album(it.id).songs.orEmpty() }

    private suspend fun serverPlaylists(): List<MediaItem> = runCatching {
        api.playlists(PLAYLISTS_TIMEOUT_MS).map(::playlistItem)
    }.getOrElse { if (it is CancellationException) throw it else emptyList() }

    /** A song of a folder: from the phone in the offline folder (no server needed), otherwise from the server. */
    private suspend fun song(folder: String, songId: String): Song =
        if (split(folder).first == OFFLINE) offlineSongs().firstOrNull { it.id == songId } ?: api.song(songId) else api.song(songId)

    private fun offlineItem() = folder(OFFLINE, "Offline verfügbar", style = null, subtitle = "${offlineSongs().size} Titel")
        .withType(MediaMetadata.MEDIA_TYPE_PLAYLIST)

    fun root(): MediaItem = folder(ROOT, "Music Manager", style = null)

    private fun folder(id: String, title: String, style: Int?, subtitle: String? = null, cover: String? = null): MediaItem {
        val extras = style?.let {
            Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(CoverProvider.uri(cover, COVER_SIZE))
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .apply { extras?.let(::setExtras) }
                    .apply { if (id.contains(':')) setSupportedCommands(FOLDER_ACTIONS) }
                    .build(),
            )
            .build()
    }

    private fun playlistItem(p: Playlist) = folder("$PLAYLIST:${p.id}", p.name, style = null, subtitle = "${p.songCount} Titel", cover = p.coverId)
        .withType(MediaMetadata.MEDIA_TYPE_PLAYLIST)

    private fun albumItem(a: Album) =
        folder("$ALBUM:${a.id}", a.name, style = null, subtitle = listOfNotNull(a.artist, a.year?.toString()).joinToString(" · "), cover = a.coverId)
            .withType(MediaMetadata.MEDIA_TYPE_ALBUM)

    private fun artistItem(a: Artist) = folder("$ARTIST:${a.id}", a.name, style = null, cover = a.coverId)
        .withType(MediaMetadata.MEDIA_TYPE_ARTIST)

    /** A song shown in a folder: playable, with the folder in its ID. */
    private fun songItem(folder: String, song: Song): MediaItem {
        val item = SongItems.mediaItem(song)
        // Without the song's JSON: lists for the car are limited in size, and the queue is made from the IDs anyway.
        // Only the mark of a song on the phone.
        val extras = if (isOffline(song.id)) Bundle().apply { putLong(SongItems.DOWNLOAD_STATUS, SongItems.STATUS_DOWNLOADED) } else null
        val metadata = item.mediaMetadata.buildUpon().setExtras(extras).setSupportedCommands(SONG_ACTIONS).build()
        return item.buildUpon().setMediaId("$folder$SEP${song.id}").setMediaMetadata(metadata).build()
    }

    private fun MediaItem.withType(type: Int) =
        buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setMediaType(type).build()).build()

    companion object {
        const val ROOT = "root"
        const val PLAYLISTS = "playlists"
        const val RECENT = "recent"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        private const val PLAYLIST = "playlist"
        private const val OFFLINE = "offline"
        private const val PLAYLISTS_TIMEOUT_MS = 5_000L
        private const val ALBUM = "album"
        private const val ARTIST = "artist"
        /** The server's smart playlist of the favorite songs. */
        private const val FAVORITES = "pl-smart-favoriten"

        /** What the favorites are called when spoken (after [spoken]). */
        private val FAVORITE_WORDS = setOf(
            "favoriten", "favorit", "favoritenliste", "favorisierte lieder", "favorisierte songs", "favorisierten lieder",
            "lieblingslieder", "lieblingssongs", "lieblingstitel", "lieblingsmusik", "lieblingsstücke", "lieblinge",
            "favorites", "favourites", "favorite songs", "favourite songs", "liked songs",
        )

        /** A request that says it means a playlist. */
        private val PLAYLIST_WORD = Regex("\\b(playlist|wiedergabeliste)\\b")

        private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")

        /** Words around a playlist's name in a request: "meine", "die Playlist …", "… Wiedergabeliste". */
        private val FILLER = Regex("^((meine|meinen|meiner|mein|my|die|den|der|das|the|playlist|wiedergabeliste)\\s+)+|(\\s+(playlist|wiedergabeliste))+$")

        /** A name as it is compared with a request: lower case, no punctuation, no filler words. */
        internal fun spoken(text: String): String {
            val plain = text.lowercase(Locale.GERMAN).replace(NOT_A_WORD, " ").trim()
            return plain.replace(FILLER, "").trim()
        }

        private const val SEARCH = "search"
        const val PLAY_ALL = "playall"
        const val SHUFFLE_ALL = "shuffleall"

        /** The buttons of an entry in the car (custom browse actions), by their session command. */
        const val ACTION_PLAY = "dev.welles.musicmanager.action.PLAY"
        const val ACTION_SHUFFLE = "dev.welles.musicmanager.action.SHUFFLE"
        const val ACTION_PLAY_NEXT = "dev.welles.musicmanager.action.PLAY_NEXT"
        const val ACTION_QUEUE = "dev.welles.musicmanager.action.QUEUE"
        private val SONG_ACTIONS = listOf(ACTION_PLAY, ACTION_PLAY_NEXT, ACTION_QUEUE)
        private val FOLDER_ACTIONS = listOf(ACTION_PLAY, ACTION_SHUFFLE, ACTION_PLAY_NEXT, ACTION_QUEUE)

        fun albumId(id: String) = "$ALBUM:$id"
        fun artistId(id: String) = "$ARTIST:$id"

        /** `android.resource://…` of one of the module's drawables: the car loads icons by URI. */
        fun resourceUri(packageName: String, resId: Int): android.net.Uri = android.net.Uri.Builder()
            .scheme(android.content.ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(packageName)
            .appendPath(resId.toString())
            .build()
        private const val SEP = '|'

        private const val COVER_SIZE = 400
        private const val RECENT_COUNT = 60
        private const val SEARCH_COUNT = 50
        private const val ARTIST_ALBUMS = 5
        private const val SERVER_PAGE = 500

        /** `kind:id` → (kind, id); a tab has no id. */
        private fun split(id: String): Pair<String, String?> =
            id.indexOf(':').let { if (it < 0) id to null else id.substring(0, it) to id.substring(it + 1) }

        /** `<folder>|<song>` → (folder, song); null for anything else. */
        fun songInFolder(mediaId: String): Pair<String, String>? {
            val at = mediaId.lastIndexOf(SEP)
            if (at <= 0 || at == mediaId.lastIndex) return null
            return mediaId.substring(0, at) to mediaId.substring(at + 1)
        }

        private fun <T> List<T>.page(page: Int, size: Int): List<T> =
            if (size <= 0 || size == Int.MAX_VALUE) this else drop(page * size).take(size)
    }
}
