using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>A file or folder inside a day of the trash.</summary>
public sealed record TrashEntryDto(string Name, bool IsDirectory, long Size, int Files, DateTime Modified);

/// <summary>A first-level folder of the trash (usually a day; <c>Date</c> then); no name for the files directly in it.</summary>
public sealed record TrashFolderDto(string? Name, DateOnly? Date, long Size, int Files, IReadOnlyList<TrashEntryDto> Entries);

/// <summary>The trash: its days, how much they hold, and after how many days they go by themselves (0: never).</summary>
public sealed record TrashDto(IReadOnlyList<TrashFolderDto> Folders, long Size, int Files, int RetentionDays);

/// <summary>What a deletion freed, and what could not be deleted.</summary>
public sealed record TrashDeleteDto(long Size, int Files, IReadOnlyList<string> Errors);

public sealed record TrashFolderRequest(string? Name);

/// <summary>The trash ("Papierkorb") in the app, as on the web page: look into it, delete a day, empty it.</summary>
public static class AppTrashEndpoints
{
    public static void MapAppTrash(this RouteGroupBuilder api)
    {
        api.MapGet("/trash", async (TrashService trash, SettingsService settings, CancellationToken ct) =>
        {
            var contents = await trash.ListAsync(ct);
            return AppApiEndpoints.Json(new TrashDto(
                contents.Folders.Select(f => new TrashFolderDto(f.Name, f.Date, f.Size, f.Files,
                    f.Entries.Select(e => new TrashEntryDto(e.Name, e.IsDirectory, e.Size, e.Files, e.Modified)).ToList())).ToList(),
                contents.Size, contents.Files, (await settings.GetAsync(ct)).TrashRetentionDays));
        });

        // Deletions are not cancelled with the request: a lost connection must not stop one halfway.
        api.MapPost("/trash/empty", async (TrashService trash) => AppApiEndpoints.Json(Result(await trash.EmptyAsync(CancellationToken.None))));

        // One day (a first-level folder); a name that is not in the trash deletes nothing.
        api.MapPost("/trash/folder/delete", async (TrashFolderRequest body, TrashService trash) =>
            string.IsNullOrWhiteSpace(body.Name)
                ? AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "name is required")
                : AppApiEndpoints.Json(Result(await trash.DeleteFolderAsync(body.Name, CancellationToken.None))));
    }

    private static TrashDeleteDto Result(TrashDeleteResult r) => new(r.Size, r.Files, r.Errors);
}
