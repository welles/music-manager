using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;

namespace MusicManager.Tests.Subsonic;

/// <summary>Moving library songs to the trash from the web frontend.</summary>
public class LibraryTrashTests
{
    [Fact]
    public async Task MovesTheFilesToTheTrashAndOutOfTheLibrary()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("A/Album/A - S.m4a", new TagSet { Title = "S", Artist = "A", AlbumArtist = "A", Album = "Album" });
        app.AddFile("A/Album/A - T.m4a", new TagSet { Title = "T", Artist = "A", AlbumArtist = "A", Album = "Album" });
        app.AddFile("B/Single/B - U.m4a", new TagSet { Title = "U", Artist = "B", AlbumArtist = "B", Album = "Single" });
        File.WriteAllBytes(Path.Combine(app.LibraryRoot, "B", "Single", "cover.jpg"), [0xFF, 0xD8, 0xFF, 0xE0, 1]);
        await app.ScanAsync();
        var s = (await app.EntryAsync(Path.Combine("A", "Album", "A - S.m4a")))!;
        var u = (await app.EntryAsync(Path.Combine("B", "Single", "B - U.m4a")))!;

        var result = await app.Get<LibraryTrashService>().MoveAsync([s.Id, u.Id, 999_999]);

        Assert.NotNull(result);
        Assert.Equal(new[] { s.Id, u.Id }.Order(), result.Moved.Order());
        Assert.Empty(result.Errors);
        Assert.Null(await app.EntryAsync(s.RelativePath));
        Assert.Null(await app.EntryAsync(u.RelativePath));
        Assert.NotNull(await app.EntryAsync(Path.Combine("A", "Album", "A - T.m4a")));

        // The files lie in the trash below their library path; the other song of the album stays.
        var trashed = Path.Combine(app.Root, "trash", DateTime.Now.ToString("yyyy-MM-dd"), LibraryTrashService.TrashFolder);
        Assert.True(File.Exists(Path.Combine(trashed, "A", "Album", "A - S.m4a")));
        Assert.True(File.Exists(Path.Combine(trashed, "B", "Single", "B - U.m4a")));
        Assert.Equal(["A - T.m4a"], Directory.GetFiles(Path.Combine(app.LibraryRoot, "A", "Album")).Select(Path.GetFileName));
        // The last song of its folder takes the cover along, and the empty folders are removed.
        Assert.False(Directory.Exists(Path.Combine(app.LibraryRoot, "B")));
        Assert.Single(Directory.GetFiles(Path.Combine(app.Root, "trash"), "cover.jpg", SearchOption.AllDirectories));
    }

    [Fact]
    public async Task ASongWhoseFileIsGoneIsOnlyRemovedFromTheIndex()
    {
        using var app = new SubsonicTestHost();
        var path = app.AddFile("A/Album/A - S.m4a", new TagSet { Title = "S", Artist = "A", AlbumArtist = "A", Album = "Album" });
        await app.ScanAsync();
        var s = (await app.EntryAsync(Path.Combine("A", "Album", "A - S.m4a")))!;
        File.Delete(path);

        var result = await app.Get<LibraryTrashService>().MoveAsync([s.Id]);

        Assert.Equal([s.Id], result!.Moved);
        Assert.Null(await app.EntryAsync(s.RelativePath));
    }
}
