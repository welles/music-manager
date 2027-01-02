using MusicManager.Core.Model;

namespace MusicManager.Core.Data;

public enum FileStatus
{
    /// <summary>Detected in the inbox, waiting for the quiet period of its group.</summary>
    Waiting,

    /// <summary>Ready for processing.</summary>
    Queued,

    /// <summary>Being worked on right now; <see cref="TrackFile.StatusReason"/> says which step.</summary>
    Processing,

    /// <summary>
    /// Analyzed, waiting for the other files of its group: releases are scored with the whole group as
    /// context. Stored as text, so no migration is needed.
    /// </summary>
    Analyzed,

    /// <summary>Uncertain match – waits for a decision in the frontend.</summary>
    NeedsReview,

    /// <summary>Neither fingerprint nor text search found the recording in MusicBrainz.</summary>
    NotInMusicBrainz,

    /// <summary>Possible duplicate of a file in the library – waits for a decision in the duplicate view.</summary>
    Duplicate,

    /// <summary>Decision made in the frontend, waiting to be written.</summary>
    Approved,

    Done,
    Error,

    /// <summary>Moved to the trash without filing it.</summary>
    Discarded,

    /// <summary>
    /// Discarded automatically: the whole-track audio comparison found it 100 % the same as a library file, which is kept.
    /// </summary>
    DuplicateDiscarded,
}

public enum DecisionSource
{
    None,
    Automatic,
    Ai,
    Manual,
    ManualTags,

    /// <summary>Tags taken from Spotify or Deezer after confirmation.</summary>
    External,
}

public sealed class InboxGroup
{
    public int Id { get; set; }

    /// <summary>Folder relative to the inbox ("" for loose files in the inbox root).</summary>
    public required string RelativeFolder { get; set; }

    public string? SourceProfile { get; set; }
    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? ProcessedAt { get; set; }

    /// <summary>True while files of this group are still being collected.</summary>
    public bool Open { get; set; } = true;

    public List<TrackFile> Files { get; set; } = [];
}

public sealed class TrackFile
{
    public int Id { get; set; }

    public int GroupId { get; set; }
    public InboxGroup? Group { get; set; }

    /// <summary>Path relative to the inbox.</summary>
    public required string RelativePath { get; set; }

    public FileStatus Status { get; set; } = FileStatus.Waiting;

    /// <summary>Short explanation of the current status: why it needs review, or the step being worked on right now.</summary>
    public string? StatusReason { get; set; }

    public string? Codec { get; set; }
    public double? DurationSeconds { get; set; }
    public int? BitrateKbps { get; set; }
    public long FileSize { get; set; }
    public DateTime FileModifiedUtc { get; set; }

    public TagSet? OriginalTags { get; set; }

    /// <summary>Tag fields exactly as found in the original file (all values of multi-value fields).</summary>
    public List<MusicManager.Core.Services.TagField> OriginalFields { get; set; } = [];
    public TagSet? CleanedTags { get; set; }

    /// <summary>"rules" or "ai".</summary>
    public string? CleanupSource { get; set; }

    public List<ReleaseCandidate> Candidates { get; set; } = [];
    public string? SelectedCandidateKey { get; set; }
    public DecisionSource Decision { get; set; }

    public AiDecisionRecord? AiDecision { get; set; }

    /// <summary>
    /// The AI's yes/no on the best candidate of a file that waits for review ("confirm" or "reject"): the button
    /// "MusicBrainz ab … Punkten" only takes candidates it said yes to. Belongs to the candidate in ReleaseId/RecordingId.
    /// </summary>
    public AiDecisionRecord? AiCandidateCheck { get; set; }

    /// <summary>AI suggestion for cleaned tags / files not in MusicBrainz.</summary>
    public AiTagSuggestion? AiSuggestion { get; set; }

    /// <summary>Hits from Spotify/Deezer/YouTube (links in the tags or search) for files not in MusicBrainz.</summary>
    public List<ExternalMatch> ExternalMatches { get; set; } = [];

    /// <summary>Source of the applied external tags ("spotify", "deezer").</summary>
    public string? ExternalSource { get; set; }

    /// <summary>Library files that may be the same recording (or another version of it).</summary>
    public List<DuplicateMatch> Duplicates { get; set; } = [];

    /// <summary>Decision in the duplicate view; null = not decided (check before writing).</summary>
    public DuplicateDecision? DuplicateDecision { get; set; }

    /// <summary>For "keep new": library file (relative) that is replaced; the new file takes over its song ID.</summary>
    public string? ReplaceLibraryPath { get; set; }

    /// <summary>Tags that will be (or were) written.</summary>
    public TagSet? FinalTags { get; set; }

    /// <summary>Target path relative to the library.</summary>
    public string? TargetPath { get; set; }

    /// <summary>AcoustID of the file (from its tags or the fingerprint lookup).</summary>
    public string? AcoustId { get; set; }

    public string? CoverSource { get; set; }

    /// <summary>Uploaded or chosen cover for manual tagging (stored in the work folder).</summary>
    public string? ManualCoverFile { get; set; }

    public bool ManuallyTagged { get; set; }

    /// <summary>Why the file was held back before filing: it looks cut short (<see cref="Pipeline.CompletenessService"/>).</summary>
    public string? CompletenessWarning { get; set; }

    /// <summary>The user confirmed the file although it looks cut short: it is filed without this check.</summary>
    public bool CompletenessAccepted { get; set; }

    /// <summary>Path in the trash where the original file was moved.</summary>
    public string? TrashPath { get; set; }

    public string? Error { get; set; }

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? CompletedAt { get; set; }

    public List<FileEvent> Events { get; set; } = [];

    public string FileName => Path.GetFileName(RelativePath);

    public ReleaseCandidate? SelectedCandidate => Candidates.FirstOrDefault(c => c.Key == SelectedCandidateKey);
}

public sealed class FileEvent
{
    public long Id { get; set; }
    public int TrackFileId { get; set; }
    public DateTimeOffset Timestamp { get; set; } = DateTimeOffset.UtcNow;
    public EventLevel Level { get; set; }
    public required string Message { get; set; }
}

public enum EventLevel
{
    Info,
    Warning,
    Error,
}

public sealed class AiDecisionRecord
{
    /// <summary>"choose" or "review".</summary>
    public required string Decision { get; set; }

    public string? ReleaseId { get; set; }
    public string? RecordingId { get; set; }
    public double Confidence { get; set; }
    public string? Reasoning { get; set; }
    public bool Accepted { get; set; }
    public string? Model { get; set; }
    public DateTimeOffset Timestamp { get; set; } = DateTimeOffset.UtcNow;
}

public sealed class AiTagSuggestion
{
    public string? Artist { get; set; }
    public List<string> Artists { get; set; } = [];
    public string? Title { get; set; }
    public string? Album { get; set; }
    public double Confidence { get; set; }
    public string? Notes { get; set; }
    public string? Model { get; set; }
}

public enum ArtistRuleKind
{
    /// <summary>Always split this artist name into individual artists.</summary>
    ForceSplit,

    /// <summary>Replace this artist name with <see cref="ArtistRule.Replacement"/>.</summary>
    ForceReplace,

    /// <summary>Never split this name (band names containing "and", "&amp;" ...).</summary>
    NoSplit,
}

public sealed class ArtistRule
{
    public int Id { get; set; }
    public ArtistRuleKind Kind { get; set; }
    public required string Pattern { get; set; }
    public string? Replacement { get; set; }
    public string? Comment { get; set; }
}

/// <summary>Pre-cleaning rules for files coming from a specific source (subfolder of the inbox).</summary>
public sealed class SourceProfile
{
    public int Id { get; set; }
    public required string Name { get; set; }

    /// <summary>First-level folder in the inbox that identifies the source.</summary>
    public required string FolderName { get; set; }

    public bool Enabled { get; set; } = true;

    /// <summary>"A,B" → two artists.</summary>
    public bool SplitCommaWithoutSpace { get; set; }

    /// <summary>Tags removed before matching (e.g. show, discnumber).</summary>
    public List<string> DeleteTags { get; set; } = [];

    /// <summary>"3/12" → "3".</summary>
    public bool TrimTrackTotal { get; set; }

    /// <summary>Drops album tags that are playlist names ("Black Music Month Playlist", the playlist in "show").</summary>
    public bool DropPlaylistAlbum { get; set; }
}

public sealed class SettingsEntry
{
    public int Id { get; set; }
    public required string Json { get; set; }
}

/// <summary>A file in the music library (index for duplicate detection).</summary>
public sealed class LibraryEntry
{
    public int Id { get; set; }

    /// <summary>Path relative to the library root.</summary>
    public required string RelativePath { get; set; }

    public long FileSize { get; set; }
    public DateTime FileModifiedUtc { get; set; }

    public string? Codec { get; set; }
    public int? BitrateKbps { get; set; }
    public double? DurationSeconds { get; set; }

    public string? Title { get; set; }
    public string? Artist { get; set; }
    public string? Album { get; set; }
    public string? AlbumArtist { get; set; }
    public string? Date { get; set; }
    public string? MbRecordingId { get; set; }
    public string? MbReleaseId { get; set; }
    public string? AcoustId { get; set; }

    /// <summary>MusicBrainz release track ID (tag MUSICBRAINZ_RELEASETRACKID).</summary>
    public string? MbTrackId { get; set; }

    /// <summary>Original release date (YYYY, YYYY-MM or YYYY-MM-DD).</summary>
    public string? OriginalDate { get; set; }

    /// <summary>MusicBrainz release types ("album", "compilation" …).</summary>
    public List<string> ReleaseTypes { get; set; } = [];

    /// <summary>Compilation flag of the file (cpil / TCMP / COMPILATION).</summary>
    public bool IsCompilation { get; set; }

    public string? Isrc { get; set; }

    /// <summary>
    /// Stable public song ID for the Subsonic API ("tr-…"). Assigned once and carried over when the
    /// file is replaced or moved; never derived again from the tags.
    /// </summary>
    public string? SongId { get; set; }

    /// <summary>When the file entered the library (carried over together with <see cref="SongId"/>).</summary>
    public DateTimeOffset? AddedAt { get; set; }

    /// <summary>Value of the MUSICMANAGER_SOURCE tag (null = not written by this tool).</summary>
    public string? TagSource { get; set; }

    /// <summary>Value of the MUSICMANAGER_GENRE_SOURCE tag ("source|confidence").</summary>
    public string? GenreOrigin { get; set; }

    /// <summary>Song ID, added date, rating and favorite as last read from or written to the file (<see cref="Model.FileMarkers.Canonical"/>).</summary>
    public string? MarkersInFile { get; set; }

    /// <summary>Tag hash stored in the file (<see cref="Services.TagHashes.TagsTag"/>); null = the file has none yet.</summary>
    public string? TagsHash { get; set; }

    /// <summary>The tags no longer match the stored hash: they were changed outside Music Manager.</summary>
    public bool TagsEditedOutside { get; set; }

    /// <summary>The embedded cover no longer matches the stored hash: it was changed outside Music Manager.</summary>
    public bool CoverEditedOutside { get; set; }

    /// <summary>Markers of a file whose song ID was taken from the file in this scan (database rebuilt or file new to it).</summary>
    [System.ComponentModel.DataAnnotations.Schema.NotMapped]
    public Model.FileMarkers? RestoredFromFile { get; set; }

    /// <summary>Raw Chromaprint fingerprint (base64 of the uint values), see <see cref="Rules.FingerprintMatcher"/>.</summary>
    public string? Fingerprint { get; set; }

    /// <summary>Fingerprinting failed (e.g. unreadable file); not retried until the file changes.</summary>
    public bool FingerprintFailed { get; set; }

    public List<string> Artists { get; set; } = [];
    public List<string> AlbumArtists { get; set; } = [];
    public List<string> Genres { get; set; } = [];
    public int? TrackNumber { get; set; }
    public int? DiscNumber { get; set; }
    public int? Year { get; set; }
    public string? MbReleaseGroupId { get; set; }
    public List<string> MbArtistIds { get; set; } = [];
    public List<string> MbAlbumArtistIds { get; set; } = [];

    /// <summary>File has an embedded cover.</summary>
    public bool HasCover { get; set; }

    /// <summary>ReplayGain track gain in dB from the file's tags; null = not normalized yet.</summary>
    public double? ReplayGainTrackGain { get; set; }

    /// <summary>ReplayGain track peak (linear, 1.0 = full scale).</summary>
    public double? ReplayGainTrackPeak { get; set; }

    /// <summary>Value of the MUSICMANAGER_RULES tag: rules version the file was tagged with.</summary>
    public string? RulesVersion { get; set; }

    /// <summary>Version of the index logic that read this entry (older entries are re-read).</summary>
    public int IndexVersion { get; set; }

    public DateTimeOffset IndexedAt { get; set; } = DateTimeOffset.UtcNow;
}

public enum DuplicateKind
{
    /// <summary>Same recording – not filed automatically.</summary>
    Duplicate,

    /// <summary>Probably another version (remix, live, remaster …) – only shown as a hint.</summary>
    OtherVersion,
}

public enum DuplicateDecision
{
    KeepNew,
    KeepExisting,
    KeepBoth,
}

/// <summary>A library file that matches a new file, with a snapshot of its data for the comparison view.</summary>
public sealed class DuplicateMatch
{
    public int LibraryEntryId { get; set; }
    public required string RelativePath { get; set; }
    public DuplicateKind Kind { get; set; }
    public required string Reason { get; set; }
    public double? Similarity { get; set; }

    public string? Title { get; set; }
    public string? Artist { get; set; }
    public string? Album { get; set; }
    public string? Date { get; set; }
    public string? Codec { get; set; }
    public int? BitrateKbps { get; set; }
    public double? DurationSeconds { get; set; }
    public long FileSize { get; set; }
    public string? MbRecordingId { get; set; }
    public string? MbReleaseId { get; set; }
    public string? TagSource { get; set; }

    /// <summary>
    /// Whole-track audio comparison with the new file (only for <see cref="DuplicateKind.Duplicate"/>): true = the same
    /// audio, just encoded differently; false = it sounds different somewhere; null = not compared (yet).
    /// </summary>
    public bool? SameAudio { get; set; }

    /// <summary>
    /// Similarity of the whole-track audio comparison (0–1, at the best alignment); null = not compared (yet) or not possible.
    /// </summary>
    public double? AudioSimilarity { get; set; }

    /// <summary>Similarity of the weakest 10-second section in the same comparison; null like <see cref="AudioSimilarity"/>.</summary>
    public double? AudioWeakest { get; set; }

    /// <summary>Length difference in seconds as the same comparison measured it (fpcalc); null like <see cref="AudioSimilarity"/>.</summary>
    public double? AudioLengthGap { get; set; }

    /// <summary>What the audio comparison found, in words; set when it ran (also when it could not compare).</summary>
    public string? AudioCheck { get; set; }

    /// <summary>
    /// The audio comparison used the new file converted to the library format (M4A/AAC), like it would be filed. Comparisons
    /// of the original file (before this was done) are run once more.
    /// </summary>
    public bool ComparedAsFiled { get; set; }
}

/// <summary>A group of library files marked as "not a duplicate" in the library check.</summary>
public sealed class DismissedDuplicateGroup
{
    public int Id { get; set; }

    /// <summary>Sorted relative paths of the group, joined with '|'.</summary>
    public required string Key { get; set; }

    public DateTimeOffset DismissedAt { get; set; } = DateTimeOffset.UtcNow;
}

/// <summary>Cached artist image (or the knowledge that none was found).</summary>
public sealed class ArtistImage
{
    public int Id { get; set; }

    /// <summary>Normalized artist name (lookup key).</summary>
    public required string Key { get; set; }

    public required string Name { get; set; }
    public string? MbArtistId { get; set; }

    /// <summary>"wikidata", "deezer", "spotify" – null if nothing was found.</summary>
    public string? Source { get; set; }

    /// <summary>Image file in the data folder (relative to it).</summary>
    public string? FilePath { get; set; }

    public DateTimeOffset FetchedAt { get; set; } = DateTimeOffset.UtcNow;
}

/// <summary>A browser (usually the installed PWA on the phone) that receives Web Push notifications.</summary>
public sealed class PushSubscription
{
    public int Id { get; set; }

    /// <summary>Push service URL of the browser (unique per subscription).</summary>
    public required string Endpoint { get; set; }

    /// <summary>Browser's public ECDH key (base64url).</summary>
    public required string P256dh { get; set; }

    /// <summary>Authentication secret (base64url).</summary>
    public required string Auth { get; set; }

    /// <summary>Short description of the device for the settings page.</summary>
    public string? Device { get; set; }

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? LastSentAt { get; set; }
}

/// <summary>A starred song, album or artist (Subsonic API), keyed by its public catalog ID.</summary>
public sealed class Star
{
    /// <summary>Public ID ("tr-…", "al-…", "ar-…"). Kept when the item is not in the library.</summary>
    public required string ItemId { get; set; }

    public DateTimeOffset StarredAt { get; set; } = DateTimeOffset.UtcNow;
}

/// <summary>User rating (1..5) of a song, album or artist, keyed by its public catalog ID.</summary>
public sealed class Rating
{
    public required string ItemId { get; set; }
    public int Value { get; set; }
}

/// <summary>Play count and last play of a song, keyed by its public song ID.</summary>
public sealed class PlayStat
{
    public required string SongId { get; set; }
    public int PlayCount { get; set; }
    public DateTimeOffset? LastPlayed { get; set; }
}

/// <summary>
/// What the audio analysis (analyzer service, <see cref="Pipeline.AudioAnalysisService"/>) found out about a song: moods,
/// tempo and genres from the audio, keyed by its public song ID. Derived data: after a lost database the library is
/// simply analyzed again.
/// </summary>
public sealed class AudioAnalysis
{
    public required string SongId { get; set; }

    /// <summary>
    /// Hash of the audio fingerprint the values belong to (<see cref="Pipeline.AudioAnalysisService.AudioKey"/>): a song
    /// whose audio was replaced gets a new fingerprint and is analyzed again; new tags or a move keep it.
    /// </summary>
    public required string AudioKey { get; set; }

    /// <summary>Analysis version of the service; a newer one analyzes the library again.</summary>
    public required string Version { get; set; }
    public DateTimeOffset AnalyzedAt { get; set; }

    /// <summary>Why the song could not be analyzed (damaged file); null = analyzed. Tried again with new audio or version.</summary>
    public string? Error { get; set; }

    public double? Bpm { get; set; }

    // Probabilities 0..1 of the classifiers.
    public double Happy { get; set; }
    public double Sad { get; set; }
    public double Relaxed { get; set; }
    public double Aggressive { get; set; }
    public double Party { get; set; }
    public double Danceable { get; set; }

    /// <summary>Sung or spoken (1) vs. instrumental (0).</summary>
    public double Voice { get; set; }
    public double Acoustic { get; set; }
    public double Electronic { get; set; }

    // Regression values, about 0..1.
    public double Approachability { get; set; }
    public double Engagement { get; set; }

    /// <summary>Discogs genres and styles from the audio, best first ("Electronic---Drum n Bass").</summary>
    public List<Model.AudioGenre> Genres { get; set; } = [];
}

/// <summary>
/// Whether a library song is complete or cut short (<see cref="Pipeline.CompletenessService"/>), keyed by its public song
/// ID. Derived data except <see cref="Accepted"/>.
/// </summary>
public sealed class CompletenessCheck
{
    public required string SongId { get; set; }

    /// <summary>The state of the song that was checked (<see cref="Pipeline.CompletenessService.Key"/>).</summary>
    public required string Key { get; set; }

    public Rules.CompletenessVerdict Verdict { get; set; }

    /// <summary>Length of the original it was compared with; null when no source knows it.</summary>
    public double? OriginalSeconds { get; set; }
    public string? OriginalSource { get; set; }

    /// <summary>A source did not answer: shown already, but checked again.</summary>
    public bool Preliminary { get; set; }

    /// <summary>The user says the song is fine as it is.</summary>
    public bool Accepted { get; set; }
    public DateTimeOffset CheckedAt { get; set; } = DateTimeOffset.UtcNow;
}

/// <summary>Playlist of the Subsonic API (public ID "pl-{Id}").</summary>
public sealed class Playlist
{
    public int Id { get; set; }
    public required string Name { get; set; }
    public string? Comment { get; set; }
    public bool Public { get; set; }
    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset ChangedAt { get; set; } = DateTimeOffset.UtcNow;

    /// <summary>Name of the playlist's M3U8 file in the library's playlist folder (null until written).</summary>
    public string? FileName { get; set; }

    /// <summary>SHA-256 of the file as last written or read; a different hash means it was edited outside the tool.</summary>
    public string? FileHash { get; set; }

    /// <summary>Entries; order by <see cref="PlaylistEntry.Position"/>.</summary>
    public List<PlaylistEntry> Entries { get; set; } = [];
}

/// <summary>One song of a playlist. Entries whose song is not in the library are kept (and hidden).</summary>
public sealed class PlaylistEntry
{
    public int Id { get; set; }
    public int PlaylistId { get; set; }
    public int Position { get; set; }
    public required string SongId { get; set; }
}

/// <summary>
/// The owner's Spotify login (a single row): its refresh token reads the owner's own and collaborative playlists, which
/// Spotify only gives out with a user login since February 2026.
/// </summary>
public sealed class SpotifyAccount
{
    public int Id { get; set; }
    public required string UserId { get; set; }
    public string? DisplayName { get; set; }
    public required string RefreshToken { get; set; }
    public DateTimeOffset ConnectedAt { get; set; } = DateTimeOffset.UtcNow;

    /// <summary>The permissions Spotify granted at the login (space separated); writing playlists needs a newer login.</summary>
    public string? Scopes { get; set; }

    /// <summary>Keep the private playlist of all tracks the library lacks (<see cref="MissingPlaylistId"/>) in step.</summary>
    public bool MissingPlaylistEnabled { get; set; }

    /// <summary>Spotify ID of that playlist once created; made anew when it was deleted on Spotify.</summary>
    public string? MissingPlaylistId { get; set; }

    public bool CanWritePlaylists => (Scopes ?? "").Split(' ').Contains("playlist-modify-private");

    public bool CanReadLikedSongs => (Scopes ?? "").Split(' ').Contains("user-library-read");

    public bool CanSaveLikedSongs => (Scopes ?? "").Split(' ').Contains("user-library-modify");
}

/// <summary>
/// A Spotify playlist Music Manager keeps in step with (public ID "pl-spotify-{Id}"): its tracks as Spotify lists them;
/// which of them are in the library is worked out when it is read, so new songs show up without another sync.
/// </summary>
public sealed class SpotifyPlaylist
{
    public int Id { get; set; }
    public required string SpotifyId { get; set; }
    public required string Name { get; set; }
    public string? Description { get; set; }
    public string? OwnerId { get; set; }
    public string? OwnerName { get; set; }
    public bool Collaborative { get; set; }
    public string? ImageUrl { get; set; }

    /// <summary>Spotify's version of the tracklist; the tracks are only read again when it changed.</summary>
    public string? SnapshotId { get; set; }

    public DateTimeOffset AddedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset? SyncedAt { get; set; }

    /// <summary>Why the last sync failed (shown on the playlists page); null after a good one.</summary>
    public string? SyncError { get; set; }

    /// <summary>Ordered by <see cref="SpotifyPlaylistTrack.Position"/>.</summary>
    public List<SpotifyPlaylistTrack> Tracks { get; set; } = [];
}

/// <summary>One track of a <see cref="SpotifyPlaylist"/> as Spotify describes it.</summary>
public sealed class SpotifyPlaylistTrack
{
    public int Id { get; set; }
    public int PlaylistId { get; set; }
    public int Position { get; set; }
    public string? SpotifyTrackId { get; set; }
    public required string Title { get; set; }
    public List<string> Artists { get; set; } = [];
    public string? Album { get; set; }
    public int? DurationMs { get; set; }
    public string? Isrc { get; set; }
    public string? ImageUrl { get; set; }
}


/// <summary>
/// A library song marked for a later check (issue #18). A player without own buttons (Symfonium in Android Auto)
/// reports a song by starring it and unstarring it again within a few seconds. One open report per song; a
/// further report of the same song counts up.
/// </summary>
public sealed class SongReport
{
    public int Id { get; set; }

    /// <summary>Public song ID ("tr-…"); stays valid when the file is re-tagged, moved or replaced.</summary>
    public required string SongId { get; set; }

    /// <summary>Title and artist when it was reported, shown when the song is no longer in the library.</summary>
    public string? Title { get; set; }

    public string? Artist { get; set; }

    public DateTimeOffset ReportedAt { get; set; } = DateTimeOffset.UtcNow;
    public DateTimeOffset LastReportedAt { get; set; } = DateTimeOffset.UtcNow;

    /// <summary>How often the song was reported while the report was open.</summary>
    public int Count { get; set; } = 1;

    public string? Note { get; set; }

    /// <summary>When it was marked as done; null = open.</summary>
    public DateTimeOffset? ResolvedAt { get; set; }
}

/// <summary>What happened to a song in a player (issue #20).</summary>
public enum PlayEventKind
{
    /// <summary>The player started the song ("now playing", <c>scrobble</c> with <c>submission=false</c>).</summary>
    Started = 0,

    /// <summary>The player counted the song as played (<c>scrobble</c> with <c>submission=true</c>).</summary>
    Played = 1,

    /// <summary>The song was starred.</summary>
    Starred = 2,

    /// <summary>The star was removed.</summary>
    Unstarred = 3,

    /// <summary>Starred and unstarred again right away: reported for a later check (issue #18).</summary>
    Reported = 4,
}

/// <summary>
/// One entry of the play history (issue #20): a song started, played, starred, unstarred or reported in a player.
/// A skip is not stored as such: it is a start without a play shortly after (see <see cref="Catalog.PlayHistoryService"/>).
/// </summary>
public sealed class PlayEvent
{
    public long Id { get; set; }

    /// <summary>Public song ID ("tr-…"); stays valid when the file is re-tagged, moved or replaced.</summary>
    public required string SongId { get; set; }

    public PlayEventKind Kind { get; set; }

    /// <summary>When it happened; for plays the time the player reported (scrobbles may arrive late).</summary>
    public DateTimeOffset At { get; set; } = DateTimeOffset.UtcNow;

    /// <summary>Client name of the Subsonic request (<c>c</c>, e.g. "Symfonium").</summary>
    public string? Client { get; set; }

    /// <summary>Title and artist at that time, shown when the song is no longer in the library.</summary>
    public string? Title { get; set; }

    public string? Artist { get; set; }
}
