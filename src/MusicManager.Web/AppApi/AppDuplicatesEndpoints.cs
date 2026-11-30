using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>A library file a new file may duplicate (kind "duplicate") or that may be another version of it ("otherVersion").</summary>
public sealed record DuplicateMatchDto(
    int LibraryEntryId, string RelativePath, string Kind, string Reason, int? SimilarityPercent, string? Title, string? Artist, string? Album,
    string? Date, string? Codec, int? BitrateKbps, double? DurationSeconds, long FileSize, string? TagSource, bool? SameAudio,
    int? AudioPercent, string? AudioCheck);

/// <summary>A new file that may duplicate songs in the library.</summary>
public sealed record DuplicateFileDto(
    int Id, string Folder, string FileName, TagsDto? Tags, string? Codec, int? BitrateKbps, double? DurationSeconds, long FileSize,
    string Source, int? AudioPercent, bool SafeToDiscard, IReadOnlyList<DuplicateMatchDto> Matches);

public sealed record DuplicatesDto(IReadOnlyList<DuplicateFileDto> Files, int DefaultPercent);

/// <summary>keepNew (with the library file it replaces), keepExisting or keepBoth.</summary>
public sealed record DuplicateDecisionRequest(string Decision, int? LibraryEntryId);

public sealed record DiscardSimilarRequest(List<int> FileIds, int Percent);

/// <summary>
/// The duplicates page in the app ("Duplikate"): new files whose song is in the library already, compared with it, and
/// the decisions of the web page (keep the new one, the existing one or both), plus discarding the same or very
/// similar recordings in one go.
/// </summary>
public static class AppDuplicatesEndpoints
{
    public static void MapAppDuplicates(this RouteGroupBuilder api)
    {
        api.MapGet("/duplicates", async (IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var files = await db.Files.AsNoTracking().Include(f => f.Group).Where(f => f.Status == FileStatus.Duplicate)
                .OrderBy(f => f.RelativePath).ToListAsync(ct);
            return AppApiEndpoints.Json(new DuplicatesDto(files.Select(File).ToList(), SameAudioChecker.DefaultDiscardPercent));
        });

        api.MapPost("/duplicates/{id:int}/resolve", async (int id, DuplicateDecisionRequest body, IDbContextFactory<AppDbContext> dbFactory,
            ReviewService review, CancellationToken ct) =>
        {
            DuplicateDecision? decision = body.Decision switch
            {
                "keepNew" => DuplicateDecision.KeepNew,
                "keepExisting" => DuplicateDecision.KeepExisting,
                "keepBoth" => DuplicateDecision.KeepBoth,
                _ => null,
            };
            if (decision == null) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Unknown decision: {body.Decision}");
            await using (var db = await dbFactory.CreateDbContextAsync(ct))
            {
                var file = await db.Files.AsNoTracking().FirstOrDefaultAsync(f => f.Id == id, ct);
                if (file == null) return AppApiEndpoints.NotFound("File");
                if (file.Status != FileStatus.Duplicate) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Datei wartet nicht mehr auf eine Entscheidung");
                if (decision == DuplicateDecision.KeepNew &&
                    !file.Duplicates.Any(d => d.Kind == DuplicateKind.Duplicate && d.LibraryEntryId == body.LibraryEntryId))
                    return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "keepNew needs the libraryEntryId of a duplicate");
            }

            try
            {
                // Not cancelled with the request: between moving the file and saving its status, an abort would leave it half done.
                await review.ResolveDuplicateAsync(id, decision.Value, body.LibraryEntryId, CancellationToken.None);
            }
            catch (InvalidOperationException e)
            {
                return AppApiEndpoints.Error(StatusCodes.Status409Conflict, e.Message);
            }

            return Results.NoContent();
        });

        // The new files whose audio is the same as in the library, only encoded differently. Like a decision, the batch is
        // not cancelled with the request (a lost connection): it finishes, and the list shows what it did.
        api.MapPost("/duplicates/discard-same", async (FileIdsRequest body, ReviewService review) =>
            AppApiEndpoints.Json(new BatchResultDto(await review.DiscardSameAudioAsync(body.FileIds ?? [], CancellationToken.None), [])));

        // The new files whose audio is at least this similar to a file in the library.
        api.MapPost("/duplicates/discard-similar", async (DiscardSimilarRequest body, ReviewService review) =>
            body.Percent is < 50 or > 100
                ? AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "percent must be between 50 and 100")
                : AppApiEndpoints.Json(new BatchResultDto(await review.DiscardSimilarAsync(body.FileIds ?? [], body.Percent, CancellationToken.None), [])));
    }

    private static string Camel(string name) => char.ToLowerInvariant(name[0]) + name[1..];

    private static int? Percent(double? similarity) => similarity is { } s ? SameAudioChecker.Percent(s) : null;

    private static DuplicateFileDto File(TrackFile f) => new(
        f.Id, f.Group?.RelativeFolder ?? Path.GetDirectoryName(f.RelativePath) ?? "", f.FileName,
        TagsDto.From(f.FinalTags ?? f.CleanedTags ?? f.OriginalTags), f.Codec, f.BitrateKbps, f.DurationSeconds, f.FileSize,
        f.ExternalSource ?? (f.ManuallyTagged ? "manuell" : "MusicBrainz"), Percent(SameAudioChecker.MostSimilar(f)?.AudioSimilarity),
        SameAudioChecker.IsSafeToDiscard(f),
        f.Duplicates.OrderBy(d => d.Kind).Select(d => new DuplicateMatchDto(
            d.LibraryEntryId, d.RelativePath, Camel(d.Kind.ToString()), d.Reason, Percent(d.Similarity), d.Title, d.Artist, d.Album, d.Date,
            d.Codec, d.BitrateKbps, d.DurationSeconds, d.FileSize, d.TagSource, d.SameAudio, Percent(d.AudioSimilarity), d.AudioCheck)).ToList());
}
