using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using MusicManager.Core.Data;

namespace MusicManager.Core.Pipeline;

/// <summary>Outcome of moving library songs to the trash.</summary>
/// <param name="Moved">Entry IDs of the songs taken out of the library (including ones whose file was already gone).</param>
/// <param name="Errors">Songs that could not be moved; they stay in the library.</param>
public sealed record LibraryTrashResult(IReadOnlyList<int> Moved, IReadOnlyList<string> Errors);

/// <summary>
/// Takes songs out of the library: the file goes to the trash (<c>&lt;date&gt;/&lt;folder&gt;/&lt;library path&gt;</c>),
/// cover files left alone in its folder go along, empty folders are removed and the index forgets the song.
/// </summary>
public sealed class LibraryTrashService(
    IDbContextFactory<AppDbContext> dbFactory,
    Storage storage,
    LibraryIndexer libraryIndexer,
    AlbumCoverService albumCovers,
    RetagService retag,
    ILogger<LibraryTrashService> logger)
{
    /// <summary>Trash folder for songs removed by hand (web frontend).</summary>
    public const string TrashFolder = "bibliothek-geloescht";

    /// <summary>
    /// Moves the given library entries to the trash. Returns null while re-tagging runs, since that job may be writing
    /// to the same files.
    /// </summary>
    public async Task<LibraryTrashResult?> MoveAsync(IReadOnlyCollection<int> entryIds, CancellationToken ct = default)
    {
        if (retag.State.Running) return null;

        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var ids = entryIds.ToList();
        var entries = await db.Library.AsNoTracking().Where(e => ids.Contains(e.Id)).Select(e => new { e.Id, e.RelativePath }).ToListAsync(ct);

        var moved = new List<int>();
        var errors = new List<string>();
        foreach (var (id, relativePath) in entries.Select(e => (e.Id, e.RelativePath)))
        {
            try
            {
                await MoveFileAsync(relativePath, TrashFolder, ct);
                moved.Add(id);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                // Reported per song, so the songs already moved are still reported (and hidden) as moved.
                logger.LogWarning(ex, "Could not move {Path} to the trash", relativePath);
                errors.Add($"{relativePath}: {ex.Message}");
            }
        }

        logger.LogInformation("{Moved} library songs moved to the trash, {Errors} errors", moved.Count, errors.Count);
        return new LibraryTrashResult(moved, errors);
    }

    /// <summary>
    /// Moves one library file to the trash below <paramref name="folder"/> and removes it from the index. A file that is
    /// already gone is only removed from the index.
    /// </summary>
    internal async Task MoveFileAsync(string relativePath, string folder, CancellationToken ct)
    {
        var path = storage.LibraryPath(relativePath);
        if (File.Exists(path))
        {
            storage.MoveToTrash(path, Path.Combine(folder, relativePath));
            try
            {
                // A cover left alone would stay with the folder and go to the next album filed there.
                albumCovers.TrashLeftovers(Path.GetDirectoryName(relativePath)!);
                Storage.DeleteEmptyDirectories(Path.GetDirectoryName(path)!, storage.LibraryRoot);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                // The song is in the trash already; a leftover folder must not keep it in the index.
                logger.LogWarning(ex, "Could not clean up the folder of {Path}", relativePath);
            }
        }

        await libraryIndexer.RemoveAsync(relativePath, ct);
    }
}
