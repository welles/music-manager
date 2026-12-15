using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;

namespace MusicManager.Tests.Subsonic;

/// <summary>"Neu taggen" gives songs without genres those of their stored audio analysis.</summary>
public class RetagAudioGenreTests
{
    private static TagSet Tags(string title) => new()
    {
        Title = title, Artist = "X", Artists = ["X"], Album = "Album", AlbumArtist = "X", AlbumArtists = ["X"], TrackNumber = 1, Date = "2020",
    };

    /// <summary>Adds a genre-less song written with <paramref name="source"/> and an analysis of its audio (or of older audio).</summary>
    private static async Task<LibraryEntry> SongAsync(SubsonicTestHost app, string name, string source, bool currentAudio = true)
    {
        var path = app.AddFile($"X/Album/{name}.m4a", Tags(name));
        if (source != "musicbrainz") TagIo.WriteM4a(path, Tags(name), null, source);
        await app.ScanAsync();
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var entry = await db.Library.SingleAsync(e => e.RelativePath == $"X/Album/{name}.m4a");
        entry.Fingerprint = $"fp-{name}";
        db.AudioAnalyses.Add(new AudioAnalysis
        {
            SongId = entry.SongId!, Version = "1",
            AudioKey = AudioAnalysisService.AudioKey(currentAudio ? entry.Fingerprint : "fp-old", false, true, entry.FileSize, entry.FileModifiedUtc)!,
            Genres = [new AudioGenre("Electronic---Drum n Bass", 0.6)],
        });
        await db.SaveChangesAsync();
        return entry;
    }

    private static async Task<RetagPreview> PreviewAsync(SubsonicTestHost app, LibraryEntry entry)
    {
        var retag = app.Get<RetagService>();
        Assert.True(await retag.StartPreviewAsync([entry.Id]));
        for (var i = 0; i < 200 && retag.State.Running; i++) await Task.Delay(50);
        var preview = Assert.Single(retag.Previews);
        Assert.Null(preview.Error);
        return preview;
    }

    [Fact]
    public async Task ASongWithoutGenresGetsThoseOfItsAnalysis()
    {
        using var app = new SubsonicTestHost();
        app.Get<MusicBrainzService>().SeedGenreNames(["electronic", "drum and bass"]);
        var entry = await SongAsync(app, "One", "deezer");

        var preview = await PreviewAsync(app, entry);

        Assert.Equal(["Drum And Bass", "Electronic"], preview.NewTags!.Genres);
        Assert.Equal(GenreOrigin.Format(GenreOrigin.Audio, GenreConfidence.Low), preview.NewTags.GenreOrigin);
        Assert.Contains("Genres aus der Audioanalyse", preview.Method);
    }

    [Fact]
    public async Task ASongTaggedByHandOrWithAnAnalysisOfOldAudioKeepsNoGenres()
    {
        using var app = new SubsonicTestHost();
        app.Get<MusicBrainzService>().SeedGenreNames(["electronic", "drum and bass"]);
        var manual = await SongAsync(app, "Manual", "manual");
        var replaced = await SongAsync(app, "Replaced", "deezer", currentAudio: false);

        Assert.Empty((await PreviewAsync(app, manual)).NewTags!.Genres);
        Assert.Empty((await PreviewAsync(app, replaced)).NewTags!.Genres);
    }

    [Fact]
    public async Task SwitchedOffTheAnalysisGivesNoGenres()
    {
        using var app = new SubsonicTestHost();
        app.Get<MusicBrainzService>().SeedGenreNames(["electronic", "drum and bass"]);
        var settings = app.Get<SettingsService>();
        var s = await settings.GetCopyAsync();
        s.UseAudioGenres = false;
        await settings.SaveAsync(s);
        var entry = await SongAsync(app, "One", "deezer");

        Assert.Empty((await PreviewAsync(app, entry)).NewTags!.Genres);
    }
}
