using MusicManager.Core.Catalog;
using MusicManager.Core.Data;
using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>A file of a library duplicate group.</summary>
public sealed record LibraryDuplicateEntryDto(
    int EntryId, string? SongId, string RelativePath, string? Title, string? Artist, string? Album, string? Codec, int? BitrateKbps,
    double? DurationSeconds, long FileSize, string? TagSource);

/// <summary>Library files that are the same recording, and why (MusicBrainz ID, fingerprint, artist/title and length).</summary>
public sealed record LibraryDuplicateGroupDto(string Key, IReadOnlyList<string> Reasons, IReadOnlyList<LibraryDuplicateEntryDto> Entries);

/// <summary>The library check for duplicates: its progress and, once checked, the groups found.</summary>
public sealed record LibraryDuplicatesDto(
    bool Running, int Progress, int Total, DateTimeOffset? Finished, IReadOnlyList<LibraryDuplicateGroupDto> Groups);

public sealed record LibraryDuplicateKeepRequest(string? Key, int EntryId);

public sealed record LibraryDuplicateKeyRequest(string? Key);

/// <summary>
/// The tab "Bibliothek prüfen" of the web page "Duplikate" in the app: check the whole library for files that are the
/// same recording, keep one of a group (the others go to the trash) or mark a group as no duplicate.
/// </summary>
public static class AppLibraryDuplicatesEndpoints
{
    public static void MapAppLibraryDuplicates(this RouteGroupBuilder api)
    {
        api.MapGet("/library/duplicates", (LibraryDuplicateScanner scanner) =>
        {
            var state = scanner.State;
            return AppApiEndpoints.Json(new LibraryDuplicatesDto(state.Running, state.Progress, state.Total, state.Finished,
                scanner.Groups.Select(g => new LibraryDuplicateGroupDto(g.Key, g.Reasons, g.Entries.Select(Entry).ToList())).ToList()));
        });

        // Runs in the background (it compares every file); the progress shows in GET.
        api.MapPost("/library/duplicates/scan", (LibraryDuplicateScanner scanner) =>
        {
            if (scanner.State.Running) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Prüfung läuft schon.");
            _ = Task.Run(() => scanner.ScanAsync(CancellationToken.None));
            return Results.Accepted();
        });

        api.MapPost("/library/duplicates/keep", async (LibraryDuplicateKeepRequest body, LibraryDuplicateScanner scanner) =>
        {
            if (Group(scanner, body.Key) is not { } group) return Gone();
            if (group.Entries.All(e => e.Id != body.EntryId)) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "The file is not in the group");
            // Not cancelled with the request: the others are moved to the trash one by one.
            return await scanner.KeepAsync(group, body.EntryId, CancellationToken.None)
                ? Results.NoContent()
                : AppApiEndpoints.Error(StatusCodes.Status409Conflict,
                    "Die Datei ist nicht mehr in der Bibliothek, es wurde nichts verschoben. Bitte die Bibliothek neu prüfen.");
        });

        api.MapPost("/library/duplicates/dismiss", async (LibraryDuplicateKeyRequest body, LibraryDuplicateScanner scanner) =>
        {
            if (Group(scanner, body.Key) is not { } group) return Gone();
            await scanner.DismissAsync(group, CancellationToken.None);
            return Results.NoContent();
        });
    }

    private static LibraryDuplicateGroup? Group(LibraryDuplicateScanner scanner, string? key) => scanner.Groups.FirstOrDefault(g => g.Key == key);

    /// <summary>The group was decided or the check ran again meanwhile (its groups are new).</summary>
    private static IResult Gone() => AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Diese Gruppe gibt es nicht mehr – bitte neu laden.");

    private static LibraryDuplicateEntryDto Entry(LibraryEntry e) => new(
        e.Id, e.SongId, e.RelativePath, e.Title, ArtistLine.Format(e.Artist, e.Artists), e.Album, e.Codec, e.BitrateKbps, e.DurationSeconds, e.FileSize, e.TagSource);
}
