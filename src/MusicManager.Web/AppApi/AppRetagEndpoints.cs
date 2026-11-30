using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Catalog;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;

namespace MusicManager.Web.AppApi;

/// <summary>One file in the edit form: its tags as they are in the file.</summary>
public sealed record EditRowDto(int EntryId, string RelativePath, int? Track, string? Title, string Artists);

/// <summary>
/// The edit form for library files. The shared fields are null when the files differ ("verschiedene"); lists are
/// joined with "; ".
/// </summary>
public sealed record EditFormDto(
    IReadOnlyList<EditRowDto> Rows, IReadOnlyList<string> Missing, string? Album, string? AlbumArtists, string? Date, string? Genres);

public sealed record EditRowRequest(int EntryId, int? Track, string? Title, string? Artists);

/// <summary>
/// The edited form. A shared field that is null (left out) stays as it is per file; any other value, empty too,
/// is set for all files.
/// </summary>
public sealed record EditRequest(List<EditRowRequest>? Rows, string? Album, string? AlbumArtists, string? Date, string? Genres);

/// <summary>The files by their song IDs or, to build the shown preview again (e.g. discarding outside edits), by entry IDs.</summary>
/// <remarks>Or all files of a library <c>Problem</c> (matching the search <c>Q</c>), as the library page lists them, without its cap.</remarks>
public sealed record RetagRequest(List<string>? SongIds, List<int>? EntryIds, bool DiscardOutsideEdits, string? Problem = null, string? Q = null);

/// <summary>The chosen files of the preview <c>Generation</c> (the one the app shows).</summary>
public sealed record RetagApplyRequest(List<int>? EntryIds, bool MovePaths, int Generation);

public sealed record TagFieldDto(string Name, IReadOnlyList<string> Values);

public sealed record RetagPreviewDto(
    int EntryId, string RelativePath, string? NewRelativePath, IReadOnlyList<TagFieldDto> Before, IReadOnlyList<TagFieldDto> After,
    string? Method, string? Error, bool Applied, bool Changed, bool TagsChanged, bool PathChanged, bool EditedOutside,
    bool DiscardsOutsideEdits, bool CanDiscardOutsideEdits);

/// <summary>The retag job (one at a time, shared with the web page) and its preview.</summary>
public sealed record RetagDto(bool Running, string? Phase, int Progress, int Total, int Generation, IReadOnlyList<RetagPreviewDto> Previews);

/// <summary>
/// Editing and retagging library files in the app, as on the web pages "Tags bearbeiten" and "Neu taggen": the
/// changes go into a preview first (the job of <see cref="RetagService"/>, shared with the web page), the chosen ones
/// are written after.
/// </summary>
public static class AppRetagEndpoints
{
    public static void MapAppRetag(this RouteGroupBuilder api)
    {
        // By song IDs, or by entry IDs for files without one (the library's problem list).
        api.MapGet("/library/edit", async (string? songIds, string? entryIds, MediaCatalog catalog, IDbContextFactory<AppDbContext> dbFactory,
            Storage storage, CancellationToken ct) =>
        {
            var byEntry = Split(entryIds).Select(id => int.TryParse(id, out var n) ? n : (int?)null).ToList();
            if (byEntry.Any(id => id == null)) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "entryIds must be numbers");
            var wanted = EntryIds(Split(songIds), await catalog.GetAsync(ct)).Concat(byEntry.Select(id => id!.Value)).Distinct().ToList();
            if (wanted.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "songIds or entryIds of library songs are required");
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var entries = await db.Library.AsNoTracking().Where(e => wanted.Contains(e.Id)).OrderBy(e => e.RelativePath).ToListAsync(ct);
            var missing = entries.Where(e => !File.Exists(storage.LibraryPath(e.RelativePath))).Select(e => e.RelativePath).ToList();
            var files = entries.Where(e => !missing.Contains(e.RelativePath))
                .Select(e => (Entry: e, Tags: TagIo.Read(storage.LibraryPath(e.RelativePath)))).ToList();
            string? Common(Func<TagSet, string?> get)
            {
                var values = files.Select(f => get(f.Tags)).Distinct().ToList();
                return values.Count == 1 ? values[0] : null;
            }

            return AppApiEndpoints.Json(new EditFormDto(
                files.Select(f => new EditRowDto(f.Entry.Id, f.Entry.RelativePath, f.Tags.TrackNumber, f.Tags.Title, Join(Names(f.Tags.Artists, f.Tags.Artist))))
                    .ToList(),
                missing,
                Common(t => t.Album), Common(t => Join(Names(t.AlbumArtists, t.AlbumArtist))), Common(t => t.Date), Common(t => Join(t.Genres))));
        });

        // The edited tags into a preview (with the own rules); written only after "Übernehmen".
        api.MapPost("/library/edit", async (EditRequest body, RetagService retag) =>
        {
            var rows = body.Rows ?? [];
            if (rows.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "No files");
            var edits = new Dictionary<int, Func<TagSet, TagSet>>();
            foreach (var row in rows)
            {
                var r = row;
                edits[r.EntryId] = t =>
                {
                    t.Title = Text(r.Title);
                    t.TrackNumber = r.Track;
                    var artists = SplitList(r.Artists);
                    t.Artists = artists;
                    t.Artist = artists.Count > 0 ? string.Join(" & ", artists) : null;
                    if (body.Album != null) t.Album = Text(body.Album);
                    if (body.AlbumArtists != null)
                    {
                        t.AlbumArtists = SplitList(body.AlbumArtists);
                        t.AlbumArtist = t.AlbumArtists.Count > 0 ? string.Join(" & ", t.AlbumArtists) : null;
                    }

                    if (body.Date != null) t.Date = Text(body.Date);
                    if (body.Genres != null) t.Genres = SplitList(body.Genres);
                    return t;
                };
            }

            return await retag.StartPreviewAsync(rows.Select(r => r.EntryId).ToList(), edits)
                ? Results.Accepted()
                : AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Es läuft bereits ein Vorgang – bitte warten.");
        });

        // Retag with the current rules (files from MusicBrainz get fresh tags from their release).
        api.MapPost("/library/retag", async (RetagRequest body, MediaCatalog catalog, LibraryCatalog library, SettingsService settings, RetagService retag,
            CancellationToken ct) =>
        {
            var entryIds = EntryIds(body.SongIds ?? [], await catalog.GetAsync(ct)).Concat(body.EntryIds ?? []).ToList();
            if (!string.IsNullOrWhiteSpace(body.Problem))
            {
                if (!AppLibraryEndpoints.TryParse(body.Problem, out var problem))
                    return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Unknown problem: {body.Problem}");
                var rulesVersion = await settings.GetRulesVersionAsync(ct);
                var tracks = (await library.GetTracksAsync(ct)).Select(t => (Track: t, Problems: t.Problems(rulesVersion)));
                entryIds.AddRange(AppLibraryEndpoints.Filter(tracks, problem, body.Q).Select(t => t.Track.Id));
            }

            entryIds = entryIds.Distinct().ToList();
            if (entryIds.Count == 0 && !string.IsNullOrWhiteSpace(body.Problem))
                return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Keine Dateien (mehr) mit diesem Problem.");
            if (entryIds.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "songIds or entryIds of library songs are required");
            return await retag.StartPreviewAsync(entryIds, null, body.DiscardOutsideEdits)
                ? Results.Accepted()
                : AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Es läuft bereits ein Vorgang – bitte warten.");
        });

        api.MapGet("/library/retag", (RetagService retag) =>
        {
            // The generation first: if a new preview starts meanwhile, the app holds an older number and writing is refused.
            var generation = retag.Generation;
            var state = retag.State;
            // While the job runs, the list is being built or written: it is sent when it is done.
            var previews = state.Running ? [] : retag.Previews.Select(Dto).ToList();
            return AppApiEndpoints.Json(new RetagDto(state.Running, state.Phase, state.Progress, state.Total, generation, previews));
        });

        // Writes the chosen previews (by file); with movePaths files whose path changes are moved.
        api.MapPost("/library/retag/apply", async (RetagApplyRequest body, RetagService retag) =>
        {
            // Another preview since (from the web page, another device): the IDs would pick changes nobody saw here.
            if (body.Generation != retag.Generation)
                return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Vorschau hat sich inzwischen geändert – bitte neu laden.");
            var chosen = (body.EntryIds ?? []).ToHashSet();
            var selected = retag.Previews.Where(p => chosen.Contains(p.EntryId) && p.Changed && !p.Applied).ToList();
            if (selected.Count == 0) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Keine der gewählten Änderungen ist offen");
            return await retag.StartApplyAsync(selected, body.MovePaths)
                ? Results.Accepted()
                : AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Es läuft bereits ein Vorgang – bitte warten.");
        });
    }

    private static List<string> Split(string? ids) => (ids ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).ToList();

    /// <summary>The library entries of songs (by their song IDs), in the given order, each once.</summary>
    private static List<int> EntryIds(IEnumerable<string> songIds, CatalogSnapshot snapshot) =>
        songIds.Select(snapshot.Song).OfType<CatalogSong>().Select(s => s.EntryId).Distinct().ToList();

    private static List<string> Names(List<string> list, string? single) => list.Count > 0 ? list : single == null ? [] : [single];

    private static string Join(IEnumerable<string> values) => string.Join("; ", values);

    private static List<string> SplitList(string? value) =>
        (value ?? "").Split(';', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries).ToList();

    private static string? Text(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();

    private static RetagPreviewDto Dto(RetagPreview p) => new(
        p.EntryId, p.RelativePath, p.NewRelativePath, p.Before.Select(Field).ToList(), p.After.Select(Field).ToList(), p.Method, p.Error, p.Applied,
        p.Changed, p.TagsChanged, p.PathChanged, p.EditedOutside, p.DiscardsOutsideEdits, p.CanDiscardOutsideEdits);

    private static TagFieldDto Field(TagField f) => new(f.Name, f.Values);
}
