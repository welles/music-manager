using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Web.Components.Shared;

namespace MusicManager.Web.AppApi;

/// <summary>Tags as the app shows them (original, cleaned, the result or a preview of it).</summary>
public sealed record TagsDto(
    string? Title, string? Artist, string? Album, string? AlbumArtist, int? TrackNumber, int? TrackCount, int? DiscNumber, int? DiscCount,
    string? Date, IReadOnlyList<string> Genres, string? Label, string? ReleaseCountry, string? ReleaseType)
{
    public static TagsDto? From(TagSet? t) => t == null
        ? null
        : new TagsDto(t.Title, t.Artist, t.Album, t.AlbumArtist, t.TrackNumber, t.TrackCount, t.DiscNumber, t.DiscCount, t.Date, t.Genres,
            t.Label, t.ReleaseCountry, t.ReleaseType);
}

/// <summary>A MusicBrainz release a file could belong to, with its score (points of the maximum, not a probability).</summary>
public sealed record CandidateDto(
    string Key, string Title, string Artist, string Release, string? ReleaseArtist, string? Date, string? Country, string? Type,
    IReadOnlyList<string> Formats, int? TrackPosition, int? TrackCount, double Score, double MaxScore, double Confidence, string MatchSource,
    string? CoverUrl, bool Selected);

/// <summary>A track at Spotify, Deezer or YouTube that may be the file.</summary>
public sealed record ExternalMatchDto(
    string Key, string Source, string SourceName, string Title, string Artist, string? Album, string? ReleaseDate, double Score, bool FromTagLink,
    string? CoverUrl, string? Url);

public sealed record AiSuggestionDto(string? Artist, string? Title, string? Album, double Confidence, string? Notes);

/// <summary>The AI's yes/no on the file's best MusicBrainz candidate, made when the file came into the queue.</summary>
public sealed record AiCheckDto(bool Fits, string? Reasoning);

/// <summary>A file waiting for a decision, as a row of the review queue.</summary>
public sealed record ReviewFileDto(
    int Id, string Folder, string FileName, string Status, string StatusLabel, string? StatusReason, TagsDto? Original,
    CandidateDto? BestCandidate, ExternalMatchDto? BestExternal, AiSuggestionDto? Ai, int Candidates, int ExternalMatches, AiCheckDto? AiCheck);

/// <summary>The batch the app started last: running, or what it did (with its problems).</summary>
public sealed record BatchStateDto(string What, bool Running, int Files, IReadOnlyList<string> Problems, DateTimeOffset At);

/// <summary>
/// The queue. Perfect: files per source for its 100 % button. Scores: the points of the best MusicBrainz candidate of every
/// file the button "MusicBrainz ab … Punkten" could take (the AI said yes to it); the app counts those at or above its threshold.
/// </summary>
public sealed record ReviewQueueDto(
    IReadOnlyList<ReviewFileDto> Files, IReadOnlyDictionary<string, int> Perfect, BatchStateDto? Batch, IReadOnlyList<double> Scores,
    double DefaultMinScore);

public sealed record FileEventDto(DateTimeOffset At, string Level, string Message);

/// <summary>Everything the file page shows: tags, candidates, matches, the file itself and its history.</summary>
public sealed record FileDetailDto(
    int Id, string Folder, string FileName, string RelativePath, string Status, string StatusLabel, string? StatusReason, bool Open,
    bool Filed, bool CanApprove, TagsDto? Original, TagsDto? Cleaned, TagsDto? Final, string? TargetPath, IReadOnlyList<CandidateDto> Candidates,
    IReadOnlyList<ExternalMatchDto> ExternalMatches, AiSuggestionDto? Ai, string? Codec, double? DurationSeconds, int? BitrateKbps,
    long FileSize, IReadOnlyList<FileEventDto> Events, bool SpotifyConfigured);

/// <summary>A candidate (MusicBrainz, by key) or a match (Spotify/Deezer/YouTube, by key) to preview, choose or rebook.</summary>
public sealed record ChoiceRequest(string? CandidateKey, string? MatchKey);

public sealed record FileIdsRequest(List<int> FileIds);

public sealed record AssignReleaseRequest(List<int> FileIds, string ReleaseId);

public sealed record SourceRequest(string Source);

/// <summary>A track found by the free search in Spotify or Deezer, to add to a file's matches.</summary>
public sealed record AddMatchRequest(string Source, string Id);

/// <summary>Take the best MusicBrainz candidate of every file with at least MinScore points and the AI's yes.</summary>
public sealed record ScoredRequest(double? MinScore);

/// <summary>What a batch action did: how many files, and what went wrong with others.</summary>
public sealed record BatchResultDto(int Done, IReadOnlyList<string> Problems);

/// <summary>A batch action runs on the server: the queue shows its progress and result as it goes.</summary>
public sealed record BatchStartedDto(int Files);

public sealed record ReleaseHitDto(
    string ReleaseId, string Title, string? Artist, string? Date, string? Country, string? Type, IReadOnlyList<string> Formats, int? TrackCount,
    string? CoverUrl);

/// <summary>
/// The review queue and the file page in the app, as on the web pages "Prüfwarteschlange" and the file detail: look at
/// candidates and matches, preview their tags, choose one, rebook a filed song, approve, retry or discard, assign a
/// release found by search, and the batch actions of the queue. Manual tagging comes with its own page.
/// </summary>
public static class AppReviewEndpoints
{
    private static readonly string[] PerfectSources = ["deezer", "spotify"];

    public static void MapAppReview(this RouteGroupBuilder api)
    {
        api.MapGet("/review", async (IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var files = await db.Files.AsNoTracking().Include(f => f.Group)
                .Where(f => ReviewService.OpenStatuses.Contains(f.Status))
                .OrderBy(f => f.Group!.RelativeFolder).ThenBy(f => f.RelativePath)
                .ToListAsync(ct);
            var perfect = PerfectSources.ToDictionary(s => s, s => files.Count(f => ReviewService.PerfectMatch(f, s) != null));
            var scores = files.Select(ReviewService.ScoredCandidate).OfType<ReleaseCandidate>().Select(c => c.Score).ToList();
            return AppApiEndpoints.Json(new ReviewQueueDto(files.Select(Row).ToList(), perfect, Batch.State, scores,
                ReviewService.DefaultMinCandidateScore));
        });

        api.MapGet("/files/{id:int}", async (int id, IDbContextFactory<AppDbContext> dbFactory, MusicManager.Core.Services.ExternalSourceService external,
            CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var file = await db.Files.AsNoTracking().Include(f => f.Group).Include(f => f.Events.OrderByDescending(e => e.Timestamp).Take(100)).FirstOrDefaultAsync(f => f.Id == id, ct);
            return file == null ? AppApiEndpoints.NotFound("File") : AppApiEndpoints.Json(Detail(file, file.FinalTags, external.SpotifyConfigured));
        });

        // The tags a candidate or match would give the file; nothing is saved.
        api.MapPost("/files/{id:int}/preview", (int id, ChoiceRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review,
            CancellationToken ct) => Run(dbFactory, id, null, ct, async () =>
            {
                var file = body.CandidateKey is { } key ? await review.PreviewCandidateAsync(id, key, ct)
                    : body.MatchKey is { } match ? await review.PreviewExternalAsync(id, match, ct)
                    : null;
                return file == null ? Missing() : AppApiEndpoints.Json(TagsDto.From(file.FinalTags));
            }));

        api.MapPost("/files/{id:int}/choose", (int id, ChoiceRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review,
            CancellationToken ct) => Run(dbFactory, id, ReviewService.OpenStatuses, ct, async () =>
            {
                if (body.CandidateKey is { } key) await review.ChooseCandidateAsync(id, key, ct);
                else if (body.MatchKey is { } match)
                {
                    var problems = await review.ApplyExternalAsync([id], match, ct);
                    if (problems.Count > 0) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, problems[0]);
                }
                else return Missing();
                return Results.NoContent();
            }));

        // Another candidate for a song that is filed already: its library file gets new tags, cover and path.
        api.MapPost("/files/{id:int}/rebook", (int id, ChoiceRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review,
            CancellationToken ct) => Run(dbFactory, id, [FileStatus.Done], ct, async () =>
            {
                if (body.CandidateKey is { } key) await review.RebookCandidateAsync(id, key, ct);
                else if (body.MatchKey is { } match) await review.RebookExternalAsync(id, match, ct);
                else return Missing();
                return Results.NoContent();
            }));

        // Files the file with the tags it has: only a file that waits for review and has a chosen candidate (as on the web).
        api.MapPost("/files/{id:int}/approve", async (int id, IDbContextFactory<AppDbContext> dbFactory, ReviewService review, CancellationToken ct) =>
        {
            await using (var db = await dbFactory.CreateDbContextAsync(ct))
            {
                var file = await db.Files.AsNoTracking().FirstOrDefaultAsync(f => f.Id == id, ct);
                if (file == null) return AppApiEndpoints.NotFound("File");
                if (!CanApprove(file)) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Kein bestätigbares Ergebnis – erst einen Kandidaten wählen");
            }

            return await Run(dbFactory, id, null, ct, async () => { await review.ApproveAsync(id, ct); return Results.NoContent(); });
        });

        api.MapPost("/files/{id:int}/retry", (int id, IDbContextFactory<AppDbContext> dbFactory, ReviewService review, CancellationToken ct) =>
            Run(dbFactory, id, ReviewService.OpenStatuses, ct, async () => { await review.RetryAsync(id, ct); return Results.NoContent(); }));

        // Moves the file to the trash without filing it.
        api.MapPost("/files/{id:int}/discard", (int id, IDbContextFactory<AppDbContext> dbFactory, ReviewService review, CancellationToken ct) =>
            Run(dbFactory, id, ReviewService.OpenStatuses, ct, async () => { await review.DiscardAsync(id, ct); return Results.NoContent(); }));

        // The batch actions take seconds per file (downloads, MusicBrainz at its rate limit): they run on the server, and the
        // queue shows how far they are (the web app's activity) and what they did.
        api.MapPost("/review/external", async (FileIdsRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review,
            ILoggerFactory logs, CancellationToken ct) =>
        {
            var ids = await OpenIdsAsync(dbFactory, body.FileIds, ct, withMatches: true);
            if (ids.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Keine der Dateien hat einen Vorschlag");
            return Background(logs, "Besten Vorschlag übernehmen", ids.Count, () => review.ApplyExternalAsync(ids, null, CancellationToken.None));
        });

        api.MapPost("/review/perfect", (SourceRequest body, ReviewService review, ILoggerFactory logs) =>
        {
            if (!PerfectSources.Contains(body.Source)) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Unknown source: {body.Source}");
            return Background(logs, $"100-%-Treffer von {MatchingPipeline.SourceName(body.Source)} übernehmen", 0,
                async () => (await review.ApplyPerfectExternalAsync(body.Source, CancellationToken.None)).Problems);
        });

        api.MapPost("/review/scored", (ScoredRequest body, ReviewService review, ILoggerFactory logs) =>
        {
            // A missing (or misspelled) minScore must not become 0 and file every candidate the AI said yes to.
            if (body.MinScore is not { } minScore || double.IsNaN(minScore) || minScore is < 0 or > 1000)
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "minScore between 0 and 1000 needed");
            return Background(logs, $"MusicBrainz-Kandidaten ab {minScore:0} Punkten übernehmen", 0,
                async () => (await review.ApplyScoredCandidatesAsync(minScore, CancellationToken.None)).Problems);
        });

        api.MapGet("/releases/search", async (string? q, ReviewService review, CancellationToken ct) =>
        {
            if (string.IsNullOrWhiteSpace(q)) return AppApiEndpoints.Json(Array.Empty<ReleaseHitDto>());
            if (q.Length > 200) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Query too long");
            try
            {
                var hits = await review.SearchReleasesAsync(q.Trim(), ct);
                return AppApiEndpoints.Json(hits.Select(r => new ReleaseHitDto(
                    r.ReleaseId, r.Title, r.ArtistString, r.Date, r.Country, Type(r), r.Formats, r.TrackCount, Cover(r.ReleaseId))).ToList());
            }
            catch (Exception e) when (IsOutside(e, ct))
            {
                return Unavailable(e);
            }
        });

        // Free search in Spotify or Deezer for one file: the hits are rated against it, nothing is saved.
        api.MapGet("/files/{id:int}/external/search", (int id, string? source, string? q, IDbContextFactory<AppDbContext> dbFactory,
            ReviewService review, CancellationToken ct) =>
        {
            if (source is null || !PerfectSources.Contains(source))
                return Task.FromResult(AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "source spotify or deezer needed"));
            if (string.IsNullOrWhiteSpace(q)) return Task.FromResult(AppApiEndpoints.Json(Array.Empty<ExternalMatchDto>()));
            if (q.Length > 200) return Task.FromResult(AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Query too long"));
            return Run(dbFactory, id, null, ct, async () =>
                AppApiEndpoints.Json((await review.SearchExternalAsync(id, source, q.Trim(), ct)).Select(External).ToList()));
        });

        // Adds a hit of the free search to the file's matches, where it can be previewed, chosen or rebooked.
        api.MapPost("/files/{id:int}/external", (int id, AddMatchRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review,
            CancellationToken ct) =>
        {
            if (!PerfectSources.Contains(body.Source) || string.IsNullOrWhiteSpace(body.Id))
                return Task.FromResult(AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "source (spotify or deezer) and id needed"));
            // Only IDs as the sources write them: 22 base62 characters (Spotify), digits without leading zero (Deezer).
            // Another spelling would be refused by Spotify (502 here) or stored next to the same Deezer track under another key.
            var pattern = body.Source == "spotify" ? "^[A-Za-z0-9]{22}$" : "^[1-9][0-9]{0,18}$";
            if (!System.Text.RegularExpressions.Regex.IsMatch(body.Id.Trim(), pattern))
                return Task.FromResult(AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Invalid {body.Source} track id"));
            return Run(dbFactory, id, ReviewService.ExternalSearchStatuses, ct, async () =>
                AppApiEndpoints.Json(External(await review.AddExternalMatchAsync(id, body.Source, body.Id.Trim(), ct))));
        });

        api.MapPost("/review/release", async (AssignReleaseRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review,
            ILoggerFactory logs, CancellationToken ct) =>
        {
            if (body.FileIds is not { Count: > 0 } || string.IsNullOrWhiteSpace(body.ReleaseId))
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "fileIds and releaseId needed");
            var ids = await OpenIdsAsync(dbFactory, body.FileIds, ct, withMatches: false);
            if (ids.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Keine der Dateien wartet noch auf eine Entscheidung");
            return Background(logs, "Release zuweisen", ids.Count, () => review.AssignReleaseAsync(ids, body.ReleaseId, CancellationToken.None));
        });
    }

    /// <summary>Of the given files those that still wait for a decision (and, if asked, have an external match).</summary>
    private static async Task<List<int>> OpenIdsAsync(IDbContextFactory<AppDbContext> dbFactory, List<int>? ids, CancellationToken ct, bool withMatches)
    {
        if (ids is not { Count: > 0 }) return [];
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var files = await db.Files.AsNoTracking().Where(f => ids.Contains(f.Id) && ReviewService.OpenStatuses.Contains(f.Status)).ToListAsync(ct);
        return files.Where(f => !withMatches || f.ExternalMatches.Count > 0).Select(f => f.Id).ToList();
    }

    /// <summary>
    /// Runs a batch after the request, one at a time (two would work on the same files). Its progress shows in the
    /// queue (and in the web app's activity), its problems too, and in the log.
    /// </summary>
    private static IResult Background(ILoggerFactory logs, string what, int files, Func<Task<List<string>>> action)
    {
        if (!Batch.TryStart(what, files)) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, $"Es läuft noch: {Batch.State?.What}");
        var log = logs.CreateLogger("AppReview");
        _ = Task.Run(async () =>
        {
            var problems = new List<string>();
            try
            {
                problems = await action();
                foreach (var problem in problems) log.LogWarning("{What}: {Problem}", what, problem);
            }
            catch (Exception e)
            {
                log.LogError(e, "{What} failed", what);
                problems.Add(e.Message);
            }
            finally
            {
                Batch.Finish(problems);
            }
        });
        return Results.Json(new BatchStartedDto(files), statusCode: StatusCodes.Status202Accepted);
    }

    /// <summary>The app's batch: at most one runs; the last one's result stays until the next starts.</summary>
    private static class Batch
    {
        private static readonly Lock Gate = new();
        private static BatchStateDto? _state;

        public static BatchStateDto? State
        {
            get
            {
                lock (Gate) return _state;
            }
        }

        public static bool TryStart(string what, int files)
        {
            lock (Gate)
            {
                if (_state is { Running: true }) return false;
                _state = new BatchStateDto(what, true, files, [], DateTimeOffset.UtcNow);
                return true;
            }
        }

        public static void Finish(List<string> problems)
        {
            lock (Gate) _state = _state! with { Running = false, Problems = problems, At = DateTimeOffset.UtcNow };
        }
    }

    /// <summary>The web page's condition for "Vorschau bestätigen".</summary>
    private static bool CanApprove(TrackFile f) =>
        f.Status == FileStatus.NeedsReview && f.FinalTags != null && f.SelectedCandidateKey != null &&
        f.StatusReason?.StartsWith("Zieldatei existiert", StringComparison.Ordinal) != true;

    /// <summary>A failure outside the server's control (MusicBrainz, a download, the disk), not a cancelled request.</summary>
    private static bool IsOutside(Exception e, CancellationToken ct) =>
        e is HttpRequestException or IOException || (e is TaskCanceledException && !ct.IsCancellationRequested);

    private static IResult Unavailable(Exception e) => AppApiEndpoints.Error(StatusCodes.Status502BadGateway, $"Gerade nicht möglich: {e.Message}");

    /// <summary>
    /// Runs an action on one file: 404 when it is not there, 409 when it is not in one of [statuses] (any if null) or
    /// ReviewService refuses (a key that is gone, "nicht einsortiert"), 502 when MusicBrainz or the disk fails.
    /// </summary>
    private static async Task<IResult> Run(IDbContextFactory<AppDbContext> dbFactory, int id, FileStatus[]? statuses, CancellationToken ct,
        Func<Task<IResult>> action)
    {
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            var status = await db.Files.Where(f => f.Id == id).Select(f => (FileStatus?)f.Status).FirstOrDefaultAsync(ct);
            if (status == null) return AppApiEndpoints.NotFound("File");
            if (statuses != null && !statuses.Contains(status.Value))
                return AppApiEndpoints.Error(StatusCodes.Status409Conflict, $"Nicht möglich, die Datei ist „{StatusChip.LabelFor(status.Value)}“");
        }

        try
        {
            return await action();
        }
        catch (InvalidOperationException e) when (e.Source?.StartsWith("System.Linq", StringComparison.Ordinal) == true)
        {
            return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Kandidat oder Vorschlag nicht (mehr) vorhanden");
        }
        catch (InvalidOperationException e) when (e.TargetSite?.DeclaringType?.Namespace?.StartsWith("MusicManager", StringComparison.Ordinal) == true)
        {
            return AppApiEndpoints.Error(StatusCodes.Status409Conflict, e.Message);
        }
        catch (Exception e) when (IsOutside(e, ct))
        {
            return Unavailable(e);
        }
    }

    private static IResult Missing() => AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "candidateKey or matchKey needed");

    private static string Camel(string name) => char.ToLowerInvariant(name[0]) + name[1..];

    private static string Folder(TrackFile f) => f.Group?.RelativeFolder ?? Path.GetDirectoryName(f.RelativePath) ?? "";

    /// <summary>The Cover Art Archive's front cover of a release (public, no key needed).</summary>
    private static string Cover(string releaseId) => $"https://coverartarchive.org/release/{releaseId}/front-250";

    private static string? Type(ReleaseAppearance r) =>
        r.PrimaryType == null ? null : string.Join(" + ", new[] { r.PrimaryType }.Concat(r.SecondaryTypes));

    private static CandidateDto Candidate(ReleaseCandidate c, string? selected) => new(
        c.Key, c.RecordingTitle, c.RecordingArtist, c.Release.Title, c.Release.ArtistString, c.Release.Date, c.Release.Country, Type(c.Release),
        c.Release.Formats, c.Release.TrackPosition, c.Release.TrackCount, c.Score, c.MaxScore, c.Confidence, c.MatchSource,
        Cover(c.Release.ReleaseId), c.Key == selected);

    private static ExternalMatchDto External(ExternalMatch m) => new(
        m.Key, m.Source, MatchingPipeline.SourceName(m.Source), m.Title, string.Join(", ", m.Artists), m.Album, m.ReleaseDate, m.Score, m.FromTagLink,
        m.CoverUrl, m.Url);

    private static AiSuggestionDto? Ai(TrackFile f) =>
        f.AiSuggestion is { } s ? new AiSuggestionDto(s.Artist, s.Title, s.Album, s.Confidence, s.Notes) : null;

    private static ReviewFileDto Row(TrackFile f) => new(
        f.Id, Folder(f), f.FileName, Camel(f.Status.ToString()), StatusChip.LabelFor(f.Status), f.StatusReason, TagsDto.From(f.OriginalTags ?? f.CleanedTags),
        f.Candidates.FirstOrDefault() is { } best ? Candidate(best, f.SelectedCandidateKey) : null,
        f.ExternalMatches.OrderByDescending(m => m.Score).FirstOrDefault() is { } ext ? External(ext) : null,
        Ai(f), f.Candidates.Count, f.ExternalMatches.Count,
        ReviewService.AiCheckOf(f) is { } check ? new AiCheckDto(check.Accepted, check.Reasoning) : null);

    private static FileDetailDto Detail(TrackFile f, TagSet? final, bool spotifyConfigured) => new(
        f.Id, Folder(f), f.FileName, f.RelativePath, Camel(f.Status.ToString()), StatusChip.LabelFor(f.Status), f.StatusReason,
        ReviewService.OpenStatuses.Contains(f.Status), f.Status == FileStatus.Done, CanApprove(f), TagsDto.From(f.OriginalTags), TagsDto.From(f.CleanedTags),
        TagsDto.From(final), f.TargetPath, f.Candidates.Select(c => Candidate(c, f.ManuallyTagged || f.ExternalSource != null ? null : f.SelectedCandidateKey)).ToList(),
        f.ExternalMatches.OrderByDescending(m => m.FromTagLink).ThenByDescending(m => m.Score).Select(External).ToList(), Ai(f), f.Codec, f.DurationSeconds, f.BitrateKbps, f.FileSize,
        f.Events.OrderByDescending(e => e.Timestamp).Take(100).Select(e => new FileEventDto(e.Timestamp, Camel(e.Level.ToString()), e.Message)).ToList(),
        spotifyConfigured);
}
