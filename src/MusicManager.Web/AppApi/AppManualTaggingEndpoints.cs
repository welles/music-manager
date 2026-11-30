using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Web.AppApi;

/// <summary>One file in manual tagging: its name and its tags.</summary>
public sealed record ManualRowDto(int Id, string FileName, int? Track, string? Artist, string? Title);

/// <summary>The manual tagging form, prefilled as on the web page.</summary>
public sealed record ManualFormDto(IReadOnlyList<ManualRowDto> Rows, string? Album, string? AlbumArtist, string? Date, string? Genres);

public sealed record ManualRowRequest(int Id, int? Track, string? Artist, string? Title);

/// <summary>The filled-in form; the cover (optional) as Base64.</summary>
public sealed record ManualTagsRequest(List<ManualRowRequest>? Rows, string? Album, string? AlbumArtist, string? Date, string? Genres, string? Cover);

/// <summary>
/// Manual tagging in the app, as on the web page "Manuell taggen": tags by hand for files that are not in MusicBrainz.
/// The own rules (artist splitting, title cleanup, file naming) still apply. An optional cover can be uploaded.
/// </summary>
public static class AppManualTaggingEndpoints
{
    private const int MaxCoverBytes = 20 * 1024 * 1024;

    public static void MapAppManualTagging(this RouteGroupBuilder api)
    {
        // The form for the given files (only those still waiting for a decision), prefilled from the best
        // Spotify/Deezer match, then the AI suggestion, then the cleaned tags.
        api.MapGet("/review/manual", async (string? ids, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            var wanted = ParseIds(ids);
            if (wanted == null) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "ids must be a comma separated list of file IDs");
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var files = await db.Files.AsNoTracking()
                .Where(f => wanted.Contains(f.Id) && ReviewService.OpenStatuses.Contains(f.Status))
                .OrderBy(f => f.RelativePath).ToListAsync(ct);

            var rows = files.Select(f =>
            {
                var t = f.CleanedTags ?? new TagSet();
                var ai = f.AiSuggestion;
                var ext = Best(f) is { } m ? ExternalSourceService.ToTagSet(m) : null;
                return new ManualRowDto(f.Id, f.FileName, ext?.TrackNumber ?? t.TrackNumber, ext?.Artist ?? ai?.Artist ?? t.Artist,
                    ext?.Title ?? ai?.Title ?? t.Title);
            }).ToList();
            var genres = files.FirstOrDefault()?.CleanedTags?.Genres is { Count: > 0 } g ? string.Join(", ", g) : null;
            return AppApiEndpoints.Json(new ManualFormDto(rows,
                MostCommon(files.Select(f => Best(f)?.Album ?? f.AiSuggestion?.Album ?? f.CleanedTags?.Album)),
                MostCommon(files.Select(f => Best(f) is { AlbumArtists.Count: > 0 } m ? string.Join(" & ", m.AlbumArtists) : f.CleanedTags?.AlbumArtist)),
                MostCommon(files.Select(f => Best(f)?.ReleaseDate ?? f.CleanedTags?.Date)),
                genres));
        });

        // Where each file would land with the form as it is; nothing is saved.
        api.MapPost("/review/manual/preview", async (ManualTagsRequest body, SettingsService settings, CancellationToken ct) =>
        {
            var rows = body.Rows ?? [];
            var rules = await settings.GetArtistRulesAsync(ct);
            var punctuation = (await settings.GetAsync(ct)).ConvertPunctuation;
            return AppApiEndpoints.Json(rows.Select(r => PathBuilder.Build(TaggingRules.Apply(Tags(body, rows.Count, r), rules, punctuation))).ToList());
        });

        // Tags the files and files them; every file must still be waiting for a decision.
        api.MapPost("/review/manual", async (ManualTagsRequest body, IDbContextFactory<AppDbContext> dbFactory, ReviewService review, CancellationToken ct) =>
        {
            var rows = body.Rows ?? [];
            if (rows.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "No files");
            if (rows.Any(r => string.IsNullOrWhiteSpace(r.Artist) || string.IsNullOrWhiteSpace(r.Title)))
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Künstler und Titel sind Pflichtfelder.");
            if (rows.Select(r => r.Id).Distinct().Count() != rows.Count)
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "A file is listed twice");

            byte[]? cover = null;
            if (!string.IsNullOrEmpty(body.Cover))
            {
                try
                {
                    cover = Convert.FromBase64String(body.Cover);
                }
                catch (FormatException)
                {
                    return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "cover is not Base64");
                }

                if (cover.Length > MaxCoverBytes) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Das Cover ist größer als 20 MB.");
            }

            var ids = rows.Select(r => r.Id).ToList();
            await using (var db = await dbFactory.CreateDbContextAsync(ct))
            {
                var open = await db.Files.CountAsync(f => ids.Contains(f.Id) && ReviewService.OpenStatuses.Contains(f.Status), ct);
                if (open != ids.Count)
                    return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Nicht mehr alle Dateien warten auf eine Entscheidung");
            }

            // Not cancelled with the request: the files are tagged together, a lost connection must not stop it halfway.
            try
            {
                await review.ApplyManualTagsAsync(rows.Select(r => (r.Id, Tags(body, rows.Count, r))).ToList(), cover, CancellationToken.None);
            }
            catch (InvalidOperationException e)
            {
                // Decided elsewhere since the check above.
                return AppApiEndpoints.Error(StatusCodes.Status409Conflict, e.Message);
            }

            return Results.NoContent();
        });
    }

    private static List<int>? ParseIds(string? ids)
    {
        var result = new List<int>();
        foreach (var part in (ids ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            if (!int.TryParse(part, out var id)) return null;
            result.Add(id);
        }

        return result;
    }

    /// <summary>The tags of one row with the common fields, built as the web page builds them.</summary>
    private static TagSet Tags(ManualTagsRequest form, int count, ManualRowRequest r) => new()
    {
        Title = r.Title?.Trim(),
        Artist = r.Artist?.Trim(),
        Album = string.IsNullOrWhiteSpace(form.Album) ? null : form.Album.Trim(),
        AlbumArtist = string.IsNullOrWhiteSpace(form.AlbumArtist) ? null : form.AlbumArtist.Trim(),
        TrackNumber = r.Track,
        TrackCount = r.Track != null ? count : null,
        Date = string.IsNullOrWhiteSpace(form.Date) ? null : form.Date.Trim(),
        Genres = (form.Genres ?? "").Split(',', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries).ToList(),
    };

    private static ExternalMatch? Best(TrackFile f) => f.ExternalMatches.OrderByDescending(m => m.Score).FirstOrDefault();

    private static string? MostCommon(IEnumerable<string?> values) =>
        values.Where(v => !string.IsNullOrWhiteSpace(v)).GroupBy(v => v).OrderByDescending(g => g.Count()).Select(g => g.Key).FirstOrDefault();
}
