namespace MusicManager.Web.AppApi;

// Objects of the app's management part (/api/v1/overview, /api/v1/statistics): read-only views of what the web app's
// "Übersicht" and "Statistik" pages show.

/// <summary>A tile of the overview: files in one stage. Tone: neutral, info, warning, error, success.</summary>
public sealed record OverviewTileDto(string Key, string Label, int Count, string Tone);

public sealed record LibraryStatusDto(int Files, int Fingerprinted, int FingerprintPending, bool Scanning);

/// <summary>A file the pipeline worked on lately.</summary>
public sealed record RecentFileDto(
    int Id, string Title, string? Artist, string? Album, string FileName, string Status, string StatusLabel, string? StatusReason,
    DateTimeOffset UpdatedAt);

public sealed record OverviewDto(
    IReadOnlyList<OverviewTileDto> Tiles,
    int Queue,
    DateTimeOffset? LastScan,
    LibraryStatusDto? Library,
    int OpenReports,
    IReadOnlyList<string> Warnings,
    IReadOnlyList<RecentFileDto> Recent);

/// <summary>A status of the file list's filter, with how many files have it.</summary>
public sealed record FileStatusCountDto(string Status, string Label, int Count);

/// <summary>
/// "Alle Dateien": the newest files first, at most <see cref="AppAdminEndpoints.MaxFiles"/> (more says
/// <see cref="Truncated"/>); the counts are for all files.
/// </summary>
public sealed record FilesDto(IReadOnlyList<RecentFileDto> Files, IReadOnlyList<FileStatusCountDto> Statuses, bool Truncated);

public sealed record ScanDto(string Message);

public sealed record StatsBucketDto(DateOnly Start, int Plays, int Skips);

public sealed record StatsSongDto(string SongId, string? Title, string? Artist, int Plays, int Skips);

public sealed record StatsArtistDto(string Name, int Plays, int Skips);

/// <summary>Kind: played, skipped, playing, starred, unstarred, reported.</summary>
public sealed record StatsEntryDto(DateTimeOffset At, string SongId, string Kind, string? Title, string? Artist, string? Client);

public sealed record StatisticsDto
{
    public int Plays { get; init; }
    public int Skips { get; init; }
    public double? SkipRate { get; init; }
    public int ListeningSeconds { get; init; }
    public int Songs { get; init; }
    public int Starred { get; init; }
    public int Reported { get; init; }
    public bool HasStarts { get; init; }
    public int Days { get; init; }

    /// <summary>day, week or month.</summary>
    public required string BucketSize { get; init; }

    public IReadOnlyList<StatsBucketDto> Buckets { get; init; } = [];
    public IReadOnlyList<StatsSongDto> TopPlayed { get; init; } = [];
    public IReadOnlyList<StatsSongDto> TopSkipped { get; init; } = [];
    public IReadOnlyList<StatsArtistDto> TopArtists { get; init; } = [];

    /// <summary>Newest first, at most <see cref="AppAdminEndpoints.MaxEntriesPerKind"/> of each kind.</summary>
    public IReadOnlyList<StatsEntryDto> Entries { get; init; } = [];

    public DateTimeOffset? FirstEvent { get; init; }
}
