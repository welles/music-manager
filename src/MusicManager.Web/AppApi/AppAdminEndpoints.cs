using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using MusicManager.Core.Catalog;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Web.Components.Shared;

namespace MusicManager.Web.AppApi;

/// <summary>
/// The management part of the app API: what the web app's overview and statistics pages show, read-only. Mapped into
/// the authenticated <c>/api/v1</c> group (same key as the player).
/// </summary>
public static class AppAdminEndpoints
{
    /// <summary>
    /// History entries sent per kind with the statistics (the web page shows them all; the phone needs the latest). Per
    /// kind, so a filter on favorites or reports still finds them behind hundreds of plays.
    /// </summary>
    public const int MaxEntriesPerKind = 150;

    /// <summary>The periods of the web page, in days; no value means everything.</summary>
    private static readonly int[] Periods = [7, 30, 365];

    private const int RecentFiles = 20;

    /// <summary>Files in the app's list, newest first (the web page shows 5000; a phone on mobile data needs fewer).</summary>
    public const int MaxFiles = 1000;

    /// <summary>The overview's tiles, in the web app's order: label, statuses, tone.</summary>
    private static readonly (string Key, string Label, FileStatus[] Statuses, string Tone)[] Tiles =
    [
        ("inbox", "Im Eingang", [FileStatus.Waiting, FileStatus.Queued], "neutral"),
        ("processing", "In Bearbeitung", [FileStatus.Processing, FileStatus.Analyzed, FileStatus.Approved], "info"),
        ("review", "Zu prüfen", [FileStatus.NeedsReview], "warning"),
        ("notInMusicBrainz", "Nicht in MusicBrainz", [FileStatus.NotInMusicBrainz], "warning"),
        ("duplicates", "Duplikate", [FileStatus.Duplicate], "warning"),
        ("errors", "Fehler", [FileStatus.Error], "error"),
        ("done", "Einsortiert", [FileStatus.Done], "success"),
    ];

    public static void MapAppAdmin(this RouteGroupBuilder api, Func<object, IResult> json)
    {
        api.MapGet("/overview", async (IDbContextFactory<AppDbContext> dbFactory, InboxScanner scanner, WorkQueue queue, LibraryIndexer indexer,
            SongReportService reports, IOptions<MusicManagerOptions> options, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var counts = await db.Files.GroupBy(f => f.Status).Select(g => new { g.Key, Count = g.Count() })
                .ToDictionaryAsync(x => x.Key, x => x.Count, ct);
            // Only what the list shows: the rows also hold large JSON columns (candidates, matches).
            var recent = await db.Files.AsNoTracking().OrderByDescending(f => f.UpdatedAt).Take(RecentFiles)
                .Select(f => new RecentRow(f.Id, f.RelativePath, f.Status, f.StatusReason, f.UpdatedAt, f.FinalTags, f.CleanedTags, f.OriginalTags))
                .ToListAsync(ct);
            var library = await indexer.GetStatusAsync(ct);
            return json(new OverviewDto(
                Tiles.Select(t => new OverviewTileDto(t.Key, t.Label, t.Statuses.Sum(s => counts.GetValueOrDefault(s)), t.Tone)).ToList(),
                queue.Count,
                scanner.LastScan,
                new LibraryStatusDto(library.Files, library.Fingerprinted, library.FingerprintPending, library.Scanning),
                await reports.CountOpenAsync(ct),
                Warnings(options.Value),
                recent.Select(Recent).ToList()));
        });

        // "Alle Dateien": status filter (comma separated, as the app names them) and a search in the inbox and target paths.
        api.MapGet("/files", async (string? status, string? q, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            var statuses = new List<FileStatus>();
            foreach (var part in (status ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
            {
                if (part.Any(char.IsDigit) || !Enum.TryParse<FileStatus>(part, ignoreCase: true, out var parsed) || !Enum.IsDefined(parsed))
                    return Results.Json(new ErrorDto($"Unknown status: {part}"), statusCode: StatusCodes.Status400BadRequest);
                statuses.Add(parsed);
            }

            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var counts = await db.Files.GroupBy(f => f.Status).Select(g => new { g.Key, Count = g.Count() })
                .ToDictionaryAsync(x => x.Key, x => x.Count, ct);
            var query = db.Files.AsNoTracking();
            if (statuses.Count > 0) query = query.Where(f => statuses.Contains(f.Status));
            if (!string.IsNullOrWhiteSpace(q))
            {
                // Compared here, not in SQLite: its lower() only knows ASCII, so "Ärzte" would not find "ärzte".
                var term = q.Trim();
                var paths = await query.OrderByDescending(f => f.UpdatedAt).Select(f => new { f.Id, f.RelativePath, f.TargetPath }).ToListAsync(ct);
                var ids = paths.Where(f => f.RelativePath.Contains(term, StringComparison.OrdinalIgnoreCase) ||
                                           (f.TargetPath?.Contains(term, StringComparison.OrdinalIgnoreCase) ?? false))
                    .Take(MaxFiles + 1).Select(f => f.Id).ToList();
                query = query.Where(f => ids.Contains(f.Id));
            }

            var rows = await query.OrderByDescending(f => f.UpdatedAt).Take(MaxFiles + 1)
                .Select(f => new RecentRow(f.Id, f.RelativePath, f.Status, f.StatusReason, f.UpdatedAt, f.FinalTags, f.CleanedTags, f.OriginalTags))
                .ToListAsync(ct);
            return json(new FilesDto(
                rows.Take(MaxFiles).Select(Recent).ToList(),
                Enum.GetValues<FileStatus>().Select(s => new FileStatusCountDto(Camel(s.ToString()), StatusChip.LabelFor(s), counts.GetValueOrDefault(s))).ToList(),
                rows.Count > MaxFiles));
        });

        // "Eingang scannen" (now: false) and "Sofort verarbeiten" (now: true, all waiting groups without the quiet period).
        api.MapPost("/inbox/scan", async (bool? now, InboxScanner scanner) =>
        {
            // Not cancelled with the request: a scan that stops halfway would leave groups half queued.
            await scanner.ScanNowAsync(now == true, CancellationToken.None);
            return json(new ScanDto(now == true ? "Alle wartenden Gruppen wurden in die Warteschlange gestellt." : "Eingang gescannt."));
        });

        // days: 7, 30, 365 or nothing for everything, like the web page's periods.
        api.MapGet("/statistics", async (int? days, PlayHistoryService history, CancellationToken ct) =>
        {
            if (days is { } requested && !Periods.Contains(requested))
                return Results.Json(new ErrorDto($"days must be one of {string.Join(", ", Periods)}"), statusCode: StatusCodes.Status400BadRequest);
            var now = DateTimeOffset.Now;
            DateTimeOffset? from = days is > 0 and var d ? new DateTimeOffset(now.LocalDateTime.Date.AddDays(1 - d)) : null;
            var r = await history.GetReportAsync(from, now, ct);
            return json(new StatisticsDto
            {
                Plays = r.Plays,
                Skips = r.Skips,
                SkipRate = r.SkipRate,
                ListeningSeconds = (int)r.ListeningTime.TotalSeconds,
                Songs = r.Songs,
                Starred = r.Starred,
                Reported = r.Reported,
                HasStarts = r.HasStarts,
                Days = r.Days,
                BucketSize = r.BucketSize.ToString().ToLowerInvariant(),
                Buckets = r.Buckets.Select(b => new StatsBucketDto(DateOnly.FromDateTime(b.Start), b.Plays, b.Skips)).ToList(),
                TopPlayed = r.TopPlayed.Select(Song).ToList(),
                TopSkipped = r.TopSkipped.Select(Song).ToList(),
                TopArtists = r.TopArtists.Select(a => new StatsArtistDto(a.Name, a.Plays, a.Skips)).ToList(),
                // Newest first, per kind at most MaxEntriesPerKind ("Läuft" goes with the plays).
                Entries = r.Entries.GroupBy(e => e.Kind == HistoryKind.Playing ? HistoryKind.Played : e.Kind)
                    .SelectMany(g => g.Take(MaxEntriesPerKind)).OrderByDescending(e => e.At)
                    .Select(e => new StatsEntryDto(e.At, e.SongId, Camel(e.Kind.ToString()), e.Title, e.Artist, e.Client)).ToList(),
                FirstEvent = r.FirstEvent,
            });
        });
    }

    private static StatsSongDto Song(SongCount s) => new(s.SongId, s.Title, s.Artist, s.Plays, s.Skips);

    private static string Camel(string name) => char.ToLowerInvariant(name[0]) + name[1..];

    private sealed record RecentRow(
        int Id, string RelativePath, FileStatus Status, string? StatusReason, DateTimeOffset UpdatedAt, TagSet? Final, TagSet? Cleaned, TagSet? Original);

    private static RecentFileDto Recent(RecentRow f)
    {
        var tags = f.Final ?? f.Cleaned ?? f.Original;
        var fileName = Path.GetFileName(f.RelativePath);
        return new RecentFileDto(
            f.Id, tags?.Title ?? fileName, tags?.Artist, tags?.Album, fileName, Camel(f.Status.ToString()), StatusChip.LabelFor(f.Status),
            StatusChip.IsActive(f.Status) ? f.StatusReason : null, f.UpdatedAt);
    }

    /// <summary>The same hints as the web overview: features that are off for want of a key.</summary>
    private static List<string> Warnings(MusicManagerOptions o)
    {
        var warnings = new List<string>();
        if (string.IsNullOrWhiteSpace(o.AcoustIdApiKey)) warnings.Add("Kein AcoustID-API-Key gesetzt – Erkennung nur über Textsuche.");
        if (string.IsNullOrWhiteSpace(o.AnthropicApiKey)) warnings.Add("Kein Anthropic-API-Key gesetzt – KI-Funktionen sind deaktiviert.");
        if (!Directory.Exists(o.InboxPath)) warnings.Add($"Eingangsordner {o.InboxPath} existiert nicht.");
        if (!Directory.Exists(o.LibraryPath)) warnings.Add($"Bibliothek {o.LibraryPath} existiert nicht.");
        return warnings;
    }
}
