using MusicManager.Core.Catalog;
using MusicManager.Core.Data;
using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>A report on the "Meldungen" page: the song as it is in the library (null when it is gone) and the report.</summary>
public sealed record ReportItemDto(
    int Id, string SongId, string? Title, string? Artist, int Count, string? Note, DateTimeOffset ReportedAt, DateTimeOffset LastReportedAt,
    DateTimeOffset? ResolvedAt, SongDto? Song);

/// <summary>Changes to a report: a new note (empty removes it) and/or done or open again.</summary>
public sealed record ReportChangeRequest(string? Note, bool? Resolved);

/// <summary>Songs to move from the library to the trash (by song ID).</summary>
public sealed record TrashRequest(List<string> SongIds);

public sealed record TrashResultDto(int Moved, IReadOnlyList<string> Errors);

/// <summary>
/// The "Meldungen" page in the app: the open reports and the last done ones, with note, done/reopen, delete and moving
/// the song to the trash, as on the web page.
/// </summary>
public static class AppReportsEndpoints
{
    private const int MaxNote = 2000;

    public static void MapAppReports(this RouteGroupBuilder api)
    {
        api.MapGet("/reports", async (SongReportService reports, MediaCatalog catalog, UserDataStore users, CancellationToken ct) =>
        {
            var snapshot = await catalog.GetAsync(ct);
            var mapper = new AppMapper(await users.GetAsync(ct), await reports.OpenSongIdsAsync(ct));
            return AppApiEndpoints.Json((await reports.GetAsync(ct: ct)).Select(r => new ReportItemDto(
                r.Id, r.SongId, r.Title, r.Artist, r.Count, r.Note, r.ReportedAt, r.LastReportedAt, r.ResolvedAt,
                snapshot.Song(r.SongId) is { } song ? mapper.Song(song) : null)).ToList());
        });

        api.MapMethods("/reports/{id:int}", ["PATCH"], async (int id, ReportChangeRequest body, SongReportService reports, CancellationToken ct) =>
        {
            if (!(await reports.GetAsync(ct: ct)).Any(r => r.Id == id)) return AppApiEndpoints.NotFound("Report");
            if (body.Note is { Length: > MaxNote }) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Note longer than {MaxNote} characters");
            if (body.Note != null) await reports.SetNoteAsync(id, body.Note, ct);
            if (body.Resolved is { } resolved) await reports.SetResolvedAsync(id, resolved, ct);
            return Results.NoContent();
        });

        // Deletes the report itself (the web page's bin); DELETE /reports/{id} takes back the last report only.
        api.MapDelete("/reports/{id:int}/all", async (int id, SongReportService reports, CancellationToken ct) =>
        {
            if (!(await reports.GetAsync(ct: ct)).Any(r => r.Id == id)) return AppApiEndpoints.NotFound("Report");
            await reports.DeleteAsync(id, ct);
            return Results.NoContent();
        });

        // Moves songs of the library to the trash, as the web app's "Papierkorb" buttons do.
        api.MapPost("/library/trash", async (TrashRequest body, MediaCatalog catalog, LibraryTrashService trash, CancellationToken ct) =>
        {
            if (body.SongIds is not { Count: > 0 }) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "songIds missing");
            var snapshot = await catalog.GetAsync(ct);
            var entries = body.SongIds.Select(snapshot.Song).OfType<CatalogSong>().Select(s => s.EntryId).ToList();
            if (entries.Count == 0) return AppApiEndpoints.NotFound("Song");
            var result = await trash.MoveAsync(entries, ct);
            if (result == null) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Neu-Taggen läuft gerade, bitte später noch einmal");
            return AppApiEndpoints.Json(new TrashResultDto(result.Moved.Count, result.Errors));
        });
    }
}
