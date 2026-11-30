package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.Report
import dev.welles.musicmanager.core.api.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Favorites and reports of songs, for the screens and the playback service alike (one per process), so a heart set in
 * the notification shows in the app at once and the other way round.
 */
class SongActions(private val api: MusicManagerApi) {
    /** Favorites changed in this run of the app, over what the songs said when they were loaded. */
    private val _favorites = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val favorites: StateFlow<Map<String, Boolean>> = _favorites.asStateFlow()

    fun isFavorite(song: Song): Boolean = _favorites.value[song.id] ?: song.starred

    /** Sets or removes the favorite on the server; on failure the heart goes back and the message is returned. */
    suspend fun setFavorite(song: Song, starred: Boolean): String? {
        val before = isFavorite(song)
        _favorites.update { it + (song.id to starred) }
        return try {
            api.setFavorite(song.id, starred)
            null
        } catch (e: ApiException) {
            _favorites.update { it + (song.id to before) }
            e.message ?: "Favorit nicht gespeichert"
        }
    }

    /** Songs whose report is on its way: a second tap meanwhile must not report them twice. */
    private val reporting = mutableSetOf<String>()

    /**
     * Flags the song for a check in Music Manager ("Meldungen"), with an optional note. Never touches the favorite:
     * this replaces the old way of unstarring a song to report it. Null while a report of the song is already on its way.
     */
    suspend fun report(song: Song, note: String? = null): Result<Report>? {
        synchronized(reporting) { if (!reporting.add(song.id)) return null }
        return try {
            Result.success(api.report(song.id, note))
        } catch (e: ApiException) {
            Result.failure(e)
        } finally {
            synchronized(reporting) { reporting.remove(song.id) }
        }
    }

    /** Reports of a song that its "Rückgängig" can still take back (a second tap adds to them). */
    private val undoable = mutableMapOf<String, MutableList<Report>>()

    internal fun keepForUndo(report: Report) = synchronized(undoable) { undoable.getOrPut(report.songId) { mutableListOf() } += report }

    internal fun forgetUndo(songId: String) = synchronized(undoable) { undoable.remove(songId) }

    /** Takes back every report of the song since its snackbar appeared; null when all went well. */
    suspend fun withdrawAll(songId: String): String? {
        val reports = synchronized(undoable) { undoable.remove(songId) }.orEmpty()
        return reports.reversed().firstNotNullOfOrNull { withdraw(it) }
    }

    /** Takes a report back right after it was made ("Rückgängig"). */
    suspend fun withdraw(report: Report): String? =
        try {
            api.withdrawReport(report.id)
            null
        } catch (e: ApiException) {
            e.message ?: "Meldung nicht zurückgenommen"
        }
}
