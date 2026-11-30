package dev.welles.musicmanager.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Objects of the Music Manager app API (/api/v1). IDs are the same as in its Subsonic API.

@Serializable
data class ArtistRef(val id: String, val name: String)

/** ReplayGain of a song: gain in dB relative to -18 LUFS, peak linear (1.0 = full scale). */
@Serializable
data class ReplayGain(val trackGain: Double? = null, val trackPeak: Double? = null)

@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val artists: List<ArtistRef> = emptyList(),
    val albumId: String,
    val album: String,
    val albumArtist: String,
    val track: Int? = null,
    val disc: Int? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    /** Length in seconds. */
    val duration: Int = 0,
    val bitRate: Int? = null,
    val suffix: String,
    val size: Long = 0,
    val coverId: String? = null,
    val replayGain: ReplayGain? = null,
    val starred: Boolean = false,
    /** The song has an open report ("Meldungen"). */
    val reported: Boolean = false,
    val playCount: Int = 0,
)

@Serializable
data class Album(
    val id: String,
    val name: String,
    val artist: String,
    val artistId: String? = null,
    val year: Int? = null,
    val songCount: Int = 0,
    val duration: Int = 0,
    val coverId: String? = null,
    val starred: Boolean = false,
    val songs: List<Song>? = null,
)

@Serializable
data class Artist(
    val id: String,
    val name: String,
    val albumCount: Int = 0,
    val coverId: String? = null,
    val starred: Boolean = false,
    val albums: List<Album>? = null,
)

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val comment: String? = null,
    /** "smart" (Music Manager's own), "spotify" or "user". */
    val kind: String,
    val readonly: Boolean = false,
    val songCount: Int = 0,
    val duration: Int = 0,
    val coverId: String? = null,
    val songs: List<Song>? = null,
)

@Serializable
data class SearchResult(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val songs: List<Song> = emptyList(),
)

/** The app version the server brings along (built from the same commit as the server). */
@Serializable
data class AppRelease(val versionCode: Int, val versionName: String, val size: Long)

@Serializable
data class ServerInfo(val apiVersion: Int, val serverVersion: String, val app: AppRelease? = null)

@Serializable
data class Report(val id: Int, val songId: String, val count: Int, val note: String? = null)

/** Album orders of [MusicManagerApi.albums]. */
enum class AlbumSort(val value: String) {
    Alphabetical("alphabetical"),
    Name("name"),
    Newest("newest"),
    Recent("recent"),
    Frequent("frequent"),
    Starred("starred"),
    Random("random"),
}

/** What the player reports about a song, for the play counts and the statistics. */
enum class PlayEvent(val value: String) {
    /** The song started (now playing). A start without a play later counts as a skip. */
    Started("started"),

    /** The song counts as played. */
    Played("played"),
}

@Serializable
internal data class ReportBody(val note: String?)

@Serializable
internal data class PlayBody(val songId: String, @SerialName("event") val event: String, val at: Long?)

@Serializable
internal data class ErrorBody(val error: String)

// Management part: overview and statistics (read-only, like the web app's pages).

/** Files in one stage of the pipeline. [tone]: neutral, info, warning, error, success. */
@Serializable
data class OverviewTile(val key: String, val label: String, val count: Int, val tone: String)

@Serializable
data class LibraryStatus(val files: Int, val fingerprinted: Int, val fingerprintPending: Int, val scanning: Boolean = false)

@Serializable
data class RecentFile(
    val id: Int,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val fileName: String,
    val status: String,
    val statusLabel: String,
    val statusReason: String? = null,
    val updatedAt: String,
)

@Serializable
data class Overview(
    val tiles: List<OverviewTile> = emptyList(),
    val queue: Int = 0,
    val lastScan: String? = null,
    val library: LibraryStatus? = null,
    val openReports: Int = 0,
    val warnings: List<String> = emptyList(),
    val recent: List<RecentFile> = emptyList(),
)

@Serializable
data class StatsBucket(val start: String, val plays: Int, val skips: Int)

@Serializable
data class StatsSong(val songId: String, val title: String? = null, val artist: String? = null, val plays: Int = 0, val skips: Int = 0)

@Serializable
data class StatsArtist(val name: String, val plays: Int = 0, val skips: Int = 0)

/** [kind]: played, skipped, playing, starred, unstarred, reported. */
@Serializable
data class StatsEntry(val at: String, val songId: String, val kind: String, val title: String? = null, val artist: String? = null, val client: String? = null)

@Serializable
data class Statistics(
    val plays: Int = 0,
    val skips: Int = 0,
    val skipRate: Double? = null,
    val listeningSeconds: Long = 0,
    val songs: Int = 0,
    val starred: Int = 0,
    val reported: Int = 0,
    val hasStarts: Boolean = false,
    val days: Int = 1,
    /** day, week or month. */
    val bucketSize: String = "day",
    val buckets: List<StatsBucket> = emptyList(),
    val topPlayed: List<StatsSong> = emptyList(),
    val topSkipped: List<StatsSong> = emptyList(),
    val topArtists: List<StatsArtist> = emptyList(),
    val entries: List<StatsEntry> = emptyList(),
    val firstEvent: String? = null,
)

/** A report on the "Meldungen" page; [song] is null when the song is no longer in the library. */
@Serializable
data class ReportItem(
    val id: Int,
    val songId: String,
    val title: String? = null,
    val artist: String? = null,
    val count: Int = 1,
    val note: String? = null,
    val reportedAt: String,
    val lastReportedAt: String,
    val resolvedAt: String? = null,
    val song: Song? = null,
)

@Serializable
data class TrashResult(val moved: Int, val errors: List<String> = emptyList())

@Serializable
internal data class ReportChange(val note: String? = null, val resolved: Boolean? = null)

@Serializable
internal data class TrashBody(val songIds: List<String>)
