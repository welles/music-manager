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
