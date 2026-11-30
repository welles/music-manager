using MudBlazor;
using MusicManager.Core.Pipeline;

namespace MusicManager.Web.Components.Shared;

/// <summary>"In den Papierkorb" for library songs, shared by every place where songs can be edited.</summary>
internal static class SongTrash
{
    /// <summary>How a single song is named in the question: its title, else its file name.</summary>
    public static string Name(string? title, string relativePath) =>
        $"„{(string.IsNullOrWhiteSpace(title) ? Path.GetFileNameWithoutExtension(relativePath) : title)}“";

    /// <summary>
    /// Asks, moves the songs to the trash and reports the outcome. <paramref name="what"/> names the songs in the
    /// question (e.g. "„Titel“" or "3 Titel"). Returns the entry IDs of the songs that left the library.
    /// </summary>
    public static async Task<IReadOnlyList<int>> ConfirmAndMoveAsync(IDialogService dialogs, ISnackbar snackbar, LibraryTrashService service,
        IReadOnlyCollection<int> entryIds, string what)
    {
        if (entryIds.Count == 0) return [];
        var ok = await dialogs.ShowMessageBoxAsync("In den Papierkorb",
            $"{what} aus der Bibliothek in den Papierkorb verschieben? Die Datei(en) liegen dort im Ordner „{LibraryTrashService.TrashFolder}“ des Tages, bis der Papierkorb geleert wird.",
            yesText: "In den Papierkorb", cancelText: "Abbrechen");
        if (ok != true) return [];

        var result = await service.MoveAsync(entryIds);
        if (result == null)
        {
            snackbar.Add("Es läuft gerade „Neu taggen“ – bitte warten.", Severity.Warning);
            return [];
        }

        if (result.Moved.Count > 0) snackbar.Add($"{result.Moved.Count} Titel in den Papierkorb verschoben.", Severity.Success);
        foreach (var error in result.Errors) snackbar.Add($"Nicht verschoben: {error}", Severity.Error);
        return result.Moved;
    }
}
