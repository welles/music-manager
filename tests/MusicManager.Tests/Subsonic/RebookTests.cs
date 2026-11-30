using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;

namespace MusicManager.Tests.Subsonic;

/// <summary>
/// "Umbuchen": another candidate for a file that is in the library already. The library file gets the new tags and moves
/// to its new path, keeping its song ID. Offline: externally tagged files without a cover URL, no genre lookup.
/// </summary>
public class RebookTests
{
    private static readonly byte[] Jpeg = [0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3, 4];

    private static TagSet Tags(string album, string title = "S") =>
        new() { Title = title, Artist = "A", AlbumArtist = "A", Album = album };

    private static async Task OfflineAsync(SubsonicTestHost app)
    {
        var settings = app.Get<SettingsService>();
        var s = await settings.GetCopyAsync();
        s.UseGenres = false;
        await settings.SaveAsync(s);
    }

    private static async Task<int> FiledAsync(SubsonicTestHost app, string targetPath, params ExternalMatch[] matches)
    {
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var file = new TrackFile
        {
            Group = new InboxGroup { RelativeFolder = "batch", Open = false },
            RelativePath = "batch/A - S.mp3",
            Status = FileStatus.Done,
            TargetPath = targetPath,
            FinalTags = Tags("Old"),
            ManuallyTagged = true,
            ExternalMatches = [.. matches],
        };
        db.Files.Add(file);
        await db.SaveChangesAsync();
        return file.Id;
    }

    private static ExternalMatch Match(string album, int? trackNumber = null) =>
        new() { Source = "deezer", Id = album, Title = "S", Artists = ["A"], Album = album, TrackNumber = trackNumber, Score = 1 };

    [Fact]
    public async Task TheLibraryFileGetsTheNewTagsAndPathAndKeepsItsSongId()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        string Lib(params string[] parts) => Path.Combine([app.LibraryRoot, .. parts]);
        var oldPath = Path.Combine("A", "Old", "A - S.m4a");
        app.AddFile(oldPath, Tags("Old"));
        File.WriteAllBytes(Lib("A", "Old", "cover.jpg"), Jpeg);
        await app.ScanAsync();
        var old = (await app.EntryAsync(oldPath))!;
        var id = await FiledAsync(app, oldPath, Match("New"));

        await app.Get<ReviewService>().RebookExternalAsync(id, "deezer:New");

        var newPath = Path.Combine("A", "New", "A - S.m4a");
        Assert.True(File.Exists(Lib(newPath)));
        Assert.Equal("New", TagIo.Read(Lib(newPath)).Album);
        // The old album's cover does not follow the song into another album, and the old folder is gone.
        Assert.False(Directory.Exists(Lib("A", "Old")));
        Assert.False(File.Exists(Lib("A", "New", "cover.jpg")));

        Assert.Null(await app.EntryAsync(oldPath));
        var entry = (await app.EntryAsync(newPath))!;
        Assert.Equal(old.SongId, entry.SongId);
        Assert.Equal(old.AddedAt, entry.AddedAt);

        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var file = await db.Files.AsNoTracking().FirstAsync(f => f.Id == id);
        Assert.Equal(FileStatus.Done, file.Status);
        Assert.Equal(newPath, file.TargetPath);
        Assert.Equal("deezer", file.ExternalSource);
        Assert.Equal(DecisionSource.External, file.Decision);
        Assert.Contains(await db.Events.Where(e => e.TrackFileId == id).Select(e => e.Message).ToListAsync(), m => m.StartsWith("Umgebucht"));
    }

    [Fact]
    public async Task ARebookAtTheSamePathKeepsCoverFingerprintAndMarkers()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        var path = Path.Combine("A", "Old", "A - S.m4a");
        var full = app.AddFile(path, Tags("Old"));
        await app.ScanAsync();
        var old = (await app.EntryAsync(path))!;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            await db.Library.Where(e => e.Id == old.Id).ExecuteUpdateAsync(s => s.SetProperty(e => e.Fingerprint, "AQAAAA=="));
        }

        var markers = TagIo.ReadMarkers(full);
        // Same album and title from another source: the path stays the same, the tags are written anew.
        var id = await FiledAsync(app, path, Match("Old", trackNumber: 7));

        await app.Get<ReviewService>().RebookExternalAsync(id, "deezer:Old");

        Assert.Equal(7, TagIo.Read(full).TrackNumber);
        Assert.Equal(markers, TagIo.ReadMarkers(full));
        var entry = (await app.EntryAsync(path))!;
        Assert.Equal(old.SongId, entry.SongId);
        Assert.Equal("AQAAAA==", entry.Fingerprint);
        await using var check = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var messages = await check.Events.Where(e => e.TrackFileId == id).Select(e => e.Message).ToListAsync();
        Assert.Contains(messages, m => m.StartsWith("Umgebucht, Tags neu geschrieben"));
        Assert.Contains(messages, m => m.Contains("bisherige Cover"));
    }

    [Fact]
    public async Task AnotherSongAtTheTargetPathIsNotTakenForTheFiledOne()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        var path = Path.Combine("A", "Old", "A - S.m4a");
        app.AddFile(path, Tags("Other album", "Other title"));
        await app.ScanAsync();
        var id = await FiledAsync(app, path, Match("New"));

        var ex = await Assert.ThrowsAsync<InvalidOperationException>(() => app.Get<ReviewService>().RebookExternalAsync(id, "deezer:New"));

        Assert.Contains("nicht mehr in der Bibliothek", ex.Message);
        Assert.Equal("Other album", TagIo.Read(Path.Combine(app.LibraryRoot, path)).Album);
    }

    [Fact]
    public async Task AKeepBothCopyKeepsItsNumberedNameWhileTheOtherCopyIsThere()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        string Lib(params string[] parts) => Path.Combine([app.LibraryRoot, .. parts]);
        var plain = Path.Combine("A", "Old", "A - S.m4a");
        var copy = Path.Combine("A", "Old", "A - S (2).m4a");
        app.AddFile(plain, Tags("Old"));
        app.AddFile(copy, Tags("Old"));
        await app.ScanAsync();
        var id = await FiledAsync(app, copy, Match("Old", trackNumber: 3));
        await using (var setup = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            await setup.Files.Where(f => f.Id == id)
                .ExecuteUpdateAsync(u => u.SetProperty(f => f.DuplicateDecision, DuplicateDecision.KeepBoth));
        }

        await app.Get<ReviewService>().RebookExternalAsync(id, "deezer:Old");

        Assert.Equal(3, TagIo.Read(Lib(copy)).TrackNumber);
        Assert.Null(TagIo.Read(Lib(plain)).TrackNumber);
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        Assert.Equal(copy, (await db.Files.AsNoTracking().FirstAsync(f => f.Id == id)).TargetPath);
    }

    [Fact]
    public async Task AKeepBothCopyGetsANumberedNameWhereTheOtherCopyIsAlready()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        string Lib(params string[] parts) => Path.Combine([app.LibraryRoot, .. parts]);
        var copy = Path.Combine("A", "Old", "A - S (2).m4a");
        app.AddFile(Path.Combine("A", "New", "A - S.m4a"), Tags("New"));
        app.AddFile(copy, Tags("Old"));
        await app.ScanAsync();
        var id = await FiledAsync(app, copy, Match("New"));
        await using (var setup = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            await setup.Files.Where(f => f.Id == id)
                .ExecuteUpdateAsync(u => u.SetProperty(f => f.DuplicateDecision, DuplicateDecision.KeepBoth));
        }

        await app.Get<ReviewService>().RebookExternalAsync(id, "deezer:New");

        var numbered = Path.Combine("A", "New", "A - S (2).m4a");
        Assert.Equal("New", TagIo.Read(Lib(numbered)).Album);
        Assert.False(File.Exists(Lib(copy)));
    }

    [Theory]
    [InlineData("A/B/X (2).m4a", "A/B/X.m4a", true)]
    [InlineData("A/B/X (12).m4a", "A/B/X.m4a", true)]
    [InlineData("A/B/X (2).m4a", "A/C/X.m4a", false)]
    [InlineData("A/B/Y (2).m4a", "A/B/X.m4a", false)]
    [InlineData("A/B/X (live).m4a", "A/B/X.m4a", false)]
    public void NumberedCopies(string path, string plain, bool expected) =>
        Assert.Equal(expected, MatchingPipeline.IsNumberedCopyOf(path, plain));

    [Fact]
    public async Task TheFolderCoverIsReplacedOnlyWhenTheSongIsAloneAndTheNewCoverIsReady()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        string Lib(params string[] parts) => Path.Combine([app.LibraryRoot, .. parts]);
        var image = await FfmpegTestTools.ImageAsync(Path.Combine(app.Root, "new.png"), 300, 300);
        var alone = Path.Combine("A", "Alone", "A - S.m4a");
        app.AddFile(alone, Tags("Alone"));
        File.WriteAllBytes(Lib("A", "Alone", "folder.jpg"), Jpeg);
        var shared = Path.Combine("A", "Shared", "A - S.m4a");
        app.AddFile(shared, Tags("Shared"));
        app.AddFile(Path.Combine("A", "Shared", "A - T.m4a"), Tags("Shared", "T"));
        File.WriteAllBytes(Lib("A", "Shared", "cover.jpg"), Jpeg);
        await app.ScanAsync();

        var covers = app.Get<AlbumCoverService>();
        await covers.ReplaceForOnlySongAsync(alone, image, null, null, CancellationToken.None);
        await covers.ReplaceForOnlySongAsync(shared, image, null, null, CancellationToken.None);

        Assert.False(File.Exists(Lib("A", "Alone", "folder.jpg")));
        Assert.NotEqual(Jpeg, File.ReadAllBytes(Lib("A", "Alone", "cover.jpg")));
        Assert.Equal(Jpeg, File.ReadAllBytes(Lib("A", "Shared", "cover.jpg")));
    }

    [Fact]
    public async Task TheFolderCoverStaysWhenNoNewCoverCanBeWritten()
    {
        using var app = new SubsonicTestHost();
        string Lib(params string[] parts) => Path.Combine([app.LibraryRoot, .. parts]);
        var alone = Path.Combine("A", "Alone", "A - S.m4a");
        app.AddFile(alone, Tags("Alone"));
        File.WriteAllBytes(Lib("A", "Alone", "cover.jpg"), Jpeg);
        await app.ScanAsync();
        var covers = app.Get<AlbumCoverService>();

        // An image that cannot be read.
        await covers.ReplaceForOnlySongAsync(alone, [1, 2, 3], null, null, CancellationToken.None);
        Assert.Equal(Jpeg, File.ReadAllBytes(Lib("A", "Alone", "cover.jpg")));

        // Folder covers switched off: an own cover is never touched.
        var settings = app.Get<SettingsService>();
        var s = await settings.GetCopyAsync();
        s.WriteCoverJpg = false;
        await settings.SaveAsync(s);
        if (await FfmpegTestTools.AvailableAsync())
        {
            var image = await FfmpegTestTools.ImageAsync(Path.Combine(app.Root, "new.png"), 300, 300);
            await covers.ReplaceForOnlySongAsync(alone, image, null, null, CancellationToken.None);
        }

        Assert.Equal(Jpeg, File.ReadAllBytes(Lib("A", "Alone", "cover.jpg")));
    }

    [Fact]
    public async Task AnOccupiedTargetPathLeavesEverythingAsItWas()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        string Lib(params string[] parts) => Path.Combine([app.LibraryRoot, .. parts]);
        var oldPath = Path.Combine("A", "Old", "A - S.m4a");
        var taken = Path.Combine("A", "New", "A - S.m4a");
        app.AddFile(oldPath, Tags("Old"));
        app.AddFile(taken, Tags("New"));
        await app.ScanAsync();
        var id = await FiledAsync(app, oldPath, Match("New"));

        var ex = await Assert.ThrowsAsync<InvalidOperationException>(() => app.Get<ReviewService>().RebookExternalAsync(id, "deezer:New"));

        Assert.Contains("existiert bereits", ex.Message);
        Assert.Equal("Old", TagIo.Read(Lib(oldPath)).Album);
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var file = await db.Files.AsNoTracking().FirstAsync(f => f.Id == id);
        Assert.Equal(oldPath, file.TargetPath);
        Assert.Null(file.ExternalSource);
    }

    [Fact]
    public async Task AFileThatIsNotFiledCannotBeRebooked()
    {
        using var app = new SubsonicTestHost();
        await OfflineAsync(app);
        var id = await FiledAsync(app, Path.Combine("A", "Old", "A - S.m4a"), Match("New"));
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            await db.Files.Where(f => f.Id == id).ExecuteUpdateAsync(s => s.SetProperty(f => f.Status, FileStatus.NeedsReview));
        }

        await Assert.ThrowsAsync<InvalidOperationException>(() => app.Get<ReviewService>().RebookExternalAsync(id, "deezer:New"));
    }

    [Fact]
    public async Task AFileMovedByRetaggingIsFoundByItsMusicBrainzIds()
    {
        using var app = new SubsonicTestHost();
        var (recording, release) = (Guid.NewGuid().ToString(), Guid.NewGuid().ToString());
        var moved = Path.Combine("A", "Renamed", "A - S.m4a");
        var tags = Tags("Renamed");
        tags.MbRecordingId = recording;
        tags.MbReleaseId = release;
        app.AddFile(moved, tags);
        await app.ScanAsync();

        var file = new TrackFile
        {
            RelativePath = "x.mp3", Status = FileStatus.Done, TargetPath = Path.Combine("A", "Old", "A - S.m4a"),
            FinalTags = new TagSet { MbRecordingId = recording, MbReleaseId = release },
        };

        Assert.Equal(moved, await app.Get<MatchingPipeline>().FindInLibraryAsync(file, CancellationToken.None));
    }
}
