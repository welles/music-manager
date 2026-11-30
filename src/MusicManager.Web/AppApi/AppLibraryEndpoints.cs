using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>A file of the library with what is wrong with it; <c>SongId</c> null when it has none (not playable).</summary>
public sealed record LibraryTrackDto(
    int EntryId, string? SongId, string RelativePath, string? Title, string? Artist, string? Album, int? BitrateKbps, IReadOnlyList<string> Problems);

/// <summary>A problem of the filter with its label and how many files have it.</summary>
public sealed record LibraryProblemDto(string Problem, string Label, int Count);

/// <summary>The files of a problem (or all), at most <see cref="AppLibraryEndpoints.MaxTracks"/>.</summary>
public sealed record LibraryTracksDto(IReadOnlyList<LibraryProblemDto> Problems, int Total, IReadOnlyList<LibraryTrackDto> Tracks, bool Truncated);

/// <summary>
/// The library's files and their problems in the app, as in the web page's list "Titel" of "Bibliothek": old rules,
/// edited outside, no MusicBrainz, no cover, no or uncertain genre, low bitrate.
/// </summary>
public static class AppLibraryEndpoints
{
    public const int MaxTracks = 1000;

    private static readonly (LibraryProblem Problem, string Label)[] Labels =
    [
        (LibraryProblem.NotFromThisTool, "nicht von diesem Tool"),
        (LibraryProblem.OldRules, "alte Regeln"),
        (LibraryProblem.EditedOutside, "extern geändert"),
        (LibraryProblem.NoMusicBrainz, "ohne MusicBrainz"),
        (LibraryProblem.NoCover, "ohne Cover"),
        (LibraryProblem.NoGenre, "ohne Genre"),
        (LibraryProblem.WeakGenre, "Genres unsicher"),
        (LibraryProblem.LowBitrate, "Bitrate < 192"),
    ];

    public static void MapAppLibrary(this RouteGroupBuilder api)
    {
        // problem: a problem's name (camelCase) or nothing for all; q: in path, title, artist or album.
        api.MapGet("/library/tracks", async (string? problem, string? q, LibraryCatalog catalog, SettingsService settings, CancellationToken ct) =>
        {
            LibraryProblem? wanted = null;
            if (!string.IsNullOrWhiteSpace(problem))
            {
                if (problem.Any(char.IsDigit) || !Enum.TryParse<LibraryProblem>(problem, true, out var parsed))
                    return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Unknown problem: {problem}");
                wanted = parsed;
            }

            var rulesVersion = await settings.GetRulesVersionAsync(ct);
            var tracks = (await catalog.GetTracksAsync(ct)).Select(t => (Track: t, Problems: t.Problems(rulesVersion))).ToList();
            var counts = Labels.Select(l => new LibraryProblemDto(Camel(l.Problem), l.Label, tracks.Count(t => t.Problems.Contains(l.Problem)))).ToList();
            var term = q?.Trim();
            var shown = tracks
                .Where(t => wanted == null || t.Problems.Contains(wanted.Value))
                .Where(t => string.IsNullOrEmpty(term) || Matches(t.Track, term))
                .OrderBy(t => t.Track.RelativePath, StringComparer.OrdinalIgnoreCase)
                .ToList();
            return AppApiEndpoints.Json(new LibraryTracksDto(counts, tracks.Count,
                shown.Take(MaxTracks).Select(t => new LibraryTrackDto(t.Track.Id, t.Track.SongId, t.Track.RelativePath, t.Track.Title, t.Track.Artist,
                    t.Track.Album, t.Track.BitrateKbps, t.Problems.Select(Camel).ToList())).ToList(),
                shown.Count > MaxTracks));
        });
    }

    private static bool Matches(LibraryTrack t, string term) =>
        t.RelativePath.Contains(term, StringComparison.OrdinalIgnoreCase) || (t.Title?.Contains(term, StringComparison.OrdinalIgnoreCase) ?? false)
        || (t.Artist?.Contains(term, StringComparison.OrdinalIgnoreCase) ?? false) || (t.Album?.Contains(term, StringComparison.OrdinalIgnoreCase) ?? false);

    private static string Camel(LibraryProblem p) => char.ToLowerInvariant(p.ToString()[0]) + p.ToString()[1..];
}
