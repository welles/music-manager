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

/** [castUrl]: where a Cast device reaches the server (`MusicManager__CastUrl`); null = the app's own address. */
@Serializable
data class ServerInfo(val apiVersion: Int, val serverVersion: String, val app: AppRelease? = null, val castUrl: String? = null)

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

/** The Spotify track a reported song was added to the liked songs as; [alreadyLiked]: it was there before. */
@Serializable
data class SpotifyLike(val trackId: String, val title: String, val artist: String = "", val alreadyLiked: Boolean = false)

@Serializable
internal data class ReportChange(val note: String? = null, val resolved: Boolean? = null)

@Serializable
internal data class TrashBody(val songIds: List<String>)

// Review queue and file page.

@Serializable
data class Tags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val trackNumber: Int? = null,
    val trackCount: Int? = null,
    val discNumber: Int? = null,
    val discCount: Int? = null,
    val date: String? = null,
    val genres: List<String> = emptyList(),
    val label: String? = null,
    val releaseCountry: String? = null,
    val releaseType: String? = null,
)

/** A MusicBrainz release the file could belong to; [score] are points of [maxScore], not a probability. */
@Serializable
data class Candidate(
    val key: String,
    val title: String,
    val artist: String,
    val release: String,
    val releaseArtist: String? = null,
    val date: String? = null,
    val country: String? = null,
    val type: String? = null,
    val formats: List<String> = emptyList(),
    val trackPosition: Int? = null,
    val trackCount: Int? = null,
    val score: Double = 0.0,
    val maxScore: Double = 0.0,
    val confidence: Double = 0.0,
    val matchSource: String = "",
    val coverUrl: String? = null,
    val selected: Boolean = false,
)

/** A track at Spotify, Deezer or YouTube; [score] is the similarity 0..1. */
@Serializable
data class ExternalMatch(
    val key: String,
    val source: String,
    val sourceName: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val releaseDate: String? = null,
    val score: Double = 0.0,
    val fromTagLink: Boolean = false,
    val coverUrl: String? = null,
    val url: String? = null,
)

/** The AI's yes/no on the file's best MusicBrainz candidate, made when the file came into the queue. */
@Serializable
data class AiCheck(val fits: Boolean, val reasoning: String? = null)

@Serializable
data class AiSuggestion(val artist: String? = null, val title: String? = null, val album: String? = null, val confidence: Double = 0.0, val notes: String? = null)

@Serializable
data class ReviewFile(
    val id: Int,
    val folder: String,
    val fileName: String,
    val status: String,
    val statusLabel: String,
    val statusReason: String? = null,
    val original: Tags? = null,
    val bestCandidate: Candidate? = null,
    val bestExternal: ExternalMatch? = null,
    val ai: AiSuggestion? = null,
    val candidates: Int = 0,
    val externalMatches: Int = 0,
    val aiCheck: AiCheck? = null,
)

/** The batch the app started last: running, or what it did. */
@Serializable
data class BatchState(val what: String, val running: Boolean, val files: Int = 0, val problems: List<String> = emptyList(), val at: String)

@Serializable
data class ReviewQueue(
    val files: List<ReviewFile> = emptyList(),
    val perfect: Map<String, Int> = emptyMap(),
    val batch: BatchState? = null,
    /** Points of the best MusicBrainz candidate of every file the AI said yes to: the "MusicBrainz ab … Punkten" button. */
    val scores: List<Double> = emptyList(),
    val defaultMinScore: Double = 100.0,
)

@Serializable
data class FileEvent(val at: String, val level: String, val message: String)

@Serializable
data class FileDetail(
    val id: Int,
    val folder: String,
    val fileName: String,
    val relativePath: String,
    val status: String,
    val statusLabel: String,
    val statusReason: String? = null,
    val open: Boolean = false,
    val filed: Boolean = false,
    /** "Vorschau bestätigen" is possible: waiting for review with a chosen candidate (as on the web page). */
    val canApprove: Boolean = false,
    val original: Tags? = null,
    val cleaned: Tags? = null,
    val final: Tags? = null,
    val targetPath: String? = null,
    val candidates: List<Candidate> = emptyList(),
    val externalMatches: List<ExternalMatch> = emptyList(),
    val ai: AiSuggestion? = null,
    val codec: String? = null,
    val durationSeconds: Double? = null,
    val bitrateKbps: Int? = null,
    val fileSize: Long = 0,
    val events: List<FileEvent> = emptyList(),
    /** The server can search Spotify (client ID and secret set); Deezer needs no key. */
    val spotifyConfigured: Boolean = false,
)

@Serializable
data class BatchResult(val done: Int, val problems: List<String> = emptyList())

/** A batch the server runs in the background; [files] it works on (0: it finds them itself). */
@Serializable
data class BatchStarted(val files: Int = 0)

@Serializable
data class ReleaseHit(
    val releaseId: String,
    val title: String,
    val artist: String? = null,
    val date: String? = null,
    val country: String? = null,
    val type: String? = null,
    val formats: List<String> = emptyList(),
    val trackCount: Int? = null,
    val coverUrl: String? = null,
)

@Serializable
internal data class ChoiceBody(val candidateKey: String? = null, val matchKey: String? = null)

@Serializable
internal data class FileIdsBody(val fileIds: List<Int>)

@Serializable
internal data class AssignReleaseBody(val fileIds: List<Int>, val releaseId: String)

@Serializable
internal data class AddMatchBody(val source: String, val id: String)

@Serializable
internal data class SourceBody(val source: String)

@Serializable
internal data class ScoredBody(val minScore: Double)

// Duplicates of new files.

/** A library file a new file may duplicate ([kind] "duplicate") or that may be another version of it ("otherVersion"). */
@Serializable
data class DuplicateMatch(
    val libraryEntryId: Int,
    val relativePath: String,
    val kind: String,
    val reason: String,
    val similarityPercent: Int? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val date: String? = null,
    val codec: String? = null,
    val bitrateKbps: Int? = null,
    val durationSeconds: Double? = null,
    val fileSize: Long = 0,
    val tagSource: String? = null,
    val sameAudio: Boolean? = null,
    val audioPercent: Int? = null,
    val audioCheck: String? = null,
)

@Serializable
data class DuplicateFile(
    val id: Int,
    val folder: String,
    val fileName: String,
    val tags: Tags? = null,
    val codec: String? = null,
    val bitrateKbps: Int? = null,
    val durationSeconds: Double? = null,
    val fileSize: Long = 0,
    val source: String = "",
    val audioPercent: Int? = null,
    val safeToDiscard: Boolean = false,
    val matches: List<DuplicateMatch> = emptyList(),
)

@Serializable
data class Duplicates(val files: List<DuplicateFile> = emptyList(), val defaultPercent: Int = 98)

@Serializable
internal data class DuplicateDecisionBody(val decision: String, val libraryEntryId: Int? = null)

@Serializable
internal data class DiscardSimilarBody(val fileIds: List<Int>, val percent: Int)

/** One file in manual tagging. */
@Serializable
data class ManualRow(val id: Int, val fileName: String = "", val track: Int? = null, val artist: String? = null, val title: String? = null)

/** The manual tagging form, prefilled by the server; sent back filled in. */
@Serializable
data class ManualForm(
    val rows: List<ManualRow>,
    val album: String? = null,
    val albumArtist: String? = null,
    val date: String? = null,
    /** Comma separated. */
    val genres: String? = null,
)

@Serializable
internal data class ManualTagsBody(
    val rows: List<ManualRow>,
    val album: String?,
    val albumArtist: String?,
    val date: String?,
    val genres: String?,
    /** Base64. */
    val cover: String? = null,
)

/** A status of the file list's filter and how many files have it. */
@Serializable
data class FileStatusCount(val status: String, val label: String, val count: Int = 0)

/** "Alle Dateien": the newest files first; [truncated] when there are more than the server sends. */
@Serializable
data class FilesPage(
    val files: List<RecentFile> = emptyList(),
    val statuses: List<FileStatusCount> = emptyList(),
    val truncated: Boolean = false,
)

@Serializable
data class ScanResult(val message: String)

@Serializable
data class TrashEntry(val name: String, val isDirectory: Boolean = false, val size: Long = 0, val files: Int = 0, val modified: String? = null)

/** A first-level folder of the trash, usually a day ([date], `yyyy-MM-dd`); no [name] for files directly in the trash. */
@Serializable
data class TrashFolder(
    val name: String? = null,
    val date: String? = null,
    val size: Long = 0,
    val files: Int = 0,
    val entries: List<TrashEntry> = emptyList(),
)

/** The trash; [retentionDays] after which days go by themselves (0: never). */
@Serializable
data class Trash(val folders: List<TrashFolder> = emptyList(), val size: Long = 0, val files: Int = 0, val retentionDays: Int = 0)

/** What a deletion freed, and what could not be deleted. */
@Serializable
data class TrashDeleted(val size: Long = 0, val files: Int = 0, val errors: List<String> = emptyList())

@Serializable
internal data class TrashFolderBody(val name: String)

/** An artist rule; [kind]: forceSplit ("Aufteilen"), forceReplace ("Ersetzen"), noSplit ("Nie aufteilen"). [id] null: new. */
@Serializable
data class ArtistRule(val id: Int? = null, val kind: String = "noSplit", val pattern: String = "", val replacement: String? = null, val comment: String? = null)

/** Pre-cleaning for the files of one inbox subfolder. [id] null: new. */
@Serializable
data class SourceProfile(
    val id: Int? = null,
    val name: String = "",
    val folderName: String = "",
    val enabled: Boolean = true,
    val splitCommaWithoutSpace: Boolean = false,
    val trimTrackTotal: Boolean = false,
    val dropPlaylistAlbum: Boolean = false,
    val deleteTags: List<String> = emptyList(),
)

@Serializable
data class Rules(
    val artistRules: List<ArtistRule> = emptyList(),
    val splitters: List<String> = emptyList(),
    val sources: List<SourceProfile> = emptyList(),
)

/** What the rules make of an artist and title. */
@Serializable
data class RuleTest(val artist: String? = null, val artists: List<String> = emptyList(), val title: String? = null, val remixer: String? = null, val path: String = "")

@Serializable
internal data class SplittersBody(val splitters: List<String>)

@Serializable
internal data class RuleTestBody(val artist: String, val title: String)

/** Which outside services have their keys on the server; settings that need a missing one do nothing. */
@Serializable
data class SettingsKeys(val anthropic: Boolean = false, val lastFm: Boolean = false, val spotify: Boolean = false, val acoustId: Boolean = false)

@Serializable
data class SpotifyAccount(
    val userId: String,
    val displayName: String? = null,
    val canWritePlaylists: Boolean = false,
    val canReadLikedSongs: Boolean = false,
    val missingPlaylistEnabled: Boolean = false,
    val missingPlaylistId: String? = null,
    /** The login may add to the liked songs (the button of reported songs); older logins need connecting again. */
    val canSaveLikedSongs: Boolean = false,
)

@Serializable
data class SpotifySync(val running: Boolean = false, val current: String? = null, val lastRun: String? = null)

@Serializable
data class SpotifyMissing(val count: Int? = null, val error: String? = null, val at: String? = null)

/** A Spotify playlist kept in step; [playlistId] is its ID among the player's playlists. */
@Serializable
data class SpotifyPlaylist(
    val id: Int,
    val playlistId: String,
    val spotifyId: String,
    val name: String,
    val ownerName: String? = null,
    val description: String? = null,
    val tracks: Int = 0,
    val matched: Int = 0,
    val syncedAt: String? = null,
    val syncError: String? = null,
)

/** Whether Spotify is set up and which account is connected, without the playlists. */
@Serializable
data class SpotifyAccountState(val configured: Boolean = false, val account: SpotifyAccount? = null)

@Serializable
data class SpotifyOverview(
    val configured: Boolean = false,
    val account: SpotifyAccount? = null,
    val sync: SpotifySync = SpotifySync(),
    val missing: SpotifyMissing? = null,
    val missingPlaylistName: String = "",
    val playlists: List<SpotifyPlaylist> = emptyList(),
)

/** A playlist of the Spotify account; [readable]: Spotify gives out its tracks (own or shared). */
@Serializable
data class SpotifyAvailable(
    val spotifyId: String,
    val name: String,
    val ownerName: String? = null,
    val tracks: Int = 0,
    val readable: Boolean = false,
    val added: Boolean = false,
)

/** A track of a Spotify playlist; [songId] when the library has it. */
@Serializable
data class SpotifyTrack(
    val position: Int,
    val title: String,
    val artist: String = "",
    val album: String? = null,
    val durationMs: Int? = null,
    val imageUrl: String? = null,
    val spotifyTrackId: String? = null,
    val songId: String? = null,
)

@Serializable
data class SpotifyPlaylistDetail(val playlist: SpotifyPlaylist, val tracks: List<SpotifyTrack> = emptyList())

@Serializable
internal data class SpotifyAddBody(val spotifyId: String)

@Serializable
internal data class SpotifyMissingBody(val enabled: Boolean)

/** One library file in the edit form. */
@Serializable
data class EditRow(val entryId: Int, val relativePath: String = "", val track: Int? = null, val title: String? = null, val artists: String = "")

/** The edit form; a shared field is null when the files differ ("verschiedene"). Lists are joined with "; ". */
@Serializable
data class EditForm(
    val rows: List<EditRow> = emptyList(),
    val missing: List<String> = emptyList(),
    val album: String? = null,
    val albumArtists: String? = null,
    val date: String? = null,
    val genres: String? = null,
)

@Serializable
internal data class EditRowBody(val entryId: Int, val track: Int?, val title: String?, val artists: String?)

/** A shared field that is null stays per file; any other value (empty too) is set for all. */
@Serializable
internal data class EditBody(val rows: List<EditRowBody>, val album: String?, val albumArtists: String?, val date: String?, val genres: String?)

@Serializable
internal data class RetagBody(
    val songIds: List<String> = emptyList(),
    val entryIds: List<Int> = emptyList(),
    val discardOutsideEdits: Boolean,
    val problem: String? = null,
    val q: String? = null,
)

@Serializable
internal data class RetagApplyBody(val entryIds: List<Int>, val movePaths: Boolean, val generation: Int)

@Serializable
data class TagField(val name: String, val values: List<String> = emptyList())

@Serializable
data class RetagPreview(
    val entryId: Int,
    val relativePath: String,
    val newRelativePath: String? = null,
    val before: List<TagField> = emptyList(),
    val after: List<TagField> = emptyList(),
    val method: String? = null,
    val error: String? = null,
    val applied: Boolean = false,
    val changed: Boolean = false,
    val tagsChanged: Boolean = false,
    val pathChanged: Boolean = false,
    val editedOutside: Boolean = false,
    val discardsOutsideEdits: Boolean = false,
    val canDiscardOutsideEdits: Boolean = false,
)

/** The retag job (shared with the web page) and, when it is not running, its preview. */
@Serializable
data class RetagState(
    val running: Boolean = false,
    val phase: String? = null,
    val progress: Int = 0,
    val total: Int = 0,
    /** Which preview this is; writing names it, so a preview replaced meanwhile is not written. */
    val generation: Int = 0,
    val previews: List<RetagPreview> = emptyList(),
)

/** A library file with what is wrong with it; [songId] null when it has none (not playable). */
@Serializable
data class LibraryTrack(
    val entryId: Int,
    val songId: String? = null,
    val relativePath: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val bitrateKbps: Int? = null,
    val problems: List<String> = emptyList(),
)

@Serializable
data class LibraryProblem(val problem: String, val label: String, val count: Int = 0)

/** The files of a problem (or all); [truncated] when there are more than the server sends. */
@Serializable
data class LibraryTracks(
    val problems: List<LibraryProblem> = emptyList(),
    val total: Int = 0,
    val tracks: List<LibraryTrack> = emptyList(),
    val truncated: Boolean = false,
)

@Serializable
data class LibraryDuplicateEntry(
    val entryId: Int,
    val songId: String? = null,
    val relativePath: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val codec: String? = null,
    val bitrateKbps: Int? = null,
    val durationSeconds: Double? = null,
    val fileSize: Long = 0,
    val tagSource: String? = null,
)

/** Library files that are the same recording, and why. */
@Serializable
data class LibraryDuplicateGroup(val key: String, val reasons: List<String> = emptyList(), val entries: List<LibraryDuplicateEntry> = emptyList())

/** The library check for duplicates: progress, and the groups once checked ([finished] null: never checked). */
@Serializable
data class LibraryDuplicates(
    val running: Boolean = false,
    val progress: Int = 0,
    val total: Int = 0,
    val finished: String? = null,
    val groups: List<LibraryDuplicateGroup> = emptyList(),
)

@Serializable
internal data class LibraryDuplicateKeepBody(val key: String, val entryId: Int)

@Serializable
internal data class LibraryDuplicateKeyBody(val key: String)

@Serializable
data class CoverJob(val running: Boolean = false, val progress: Int = 0, val total: Int = 0, val written: Int = 0, val notFound: Int = 0)

@Serializable
data class SquareJob(
    val running: Boolean = false,
    val phase: String? = null,
    val progress: Int = 0,
    val total: Int = 0,
    val squared: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val thumbnailProgress: Int = 0,
    val thumbnailTotal: Int = 0,
)

@Serializable
data class ReplayGainJob(
    val running: Boolean = false,
    val progress: Int = 0,
    val total: Int = 0,
    val written: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
)

/** The maintenance jobs of the settings page; [replayGainMissing]: songs without the ReplayGain tag. */
@Serializable
data class Maintenance(
    val covers: CoverJob = CoverJob(),
    val squares: SquareJob = SquareJob(),
    val replayGain: ReplayGainJob = ReplayGainJob(),
    val replayGainMissing: Int = 0,
) {
    val running: Boolean get() = covers.running || squares.running || replayGain.running
}
