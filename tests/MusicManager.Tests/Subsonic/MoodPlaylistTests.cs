using System.Net;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using MusicManager.Core.Catalog;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;

namespace MusicManager.Tests.Subsonic;

/// <summary>Mood playlists from the audio analysis, and the background analysis of the library.</summary>
public class MoodPlaylistTests
{
    private static LibraryEntry Song(int i) => new()
    {
        RelativePath = $"Artist/Album/{i:00}.m4a", SongId = $"tr-{i:00}", Title = $"Song {i:00}", Artist = "Artist", Artists = ["Artist"],
        AlbumArtist = "Artist", AlbumArtists = ["Artist"], Album = "Album", TrackNumber = i, DurationSeconds = 100, FileSize = 1000,
        AddedAt = DateTimeOffset.UtcNow, Fingerprint = $"fp-{i}",
    };

    /// <summary>The audio key of <see cref="Song"/>'s fingerprint for a song ID "tr-NN".</summary>
    private static string KeyOf(string songId) =>
        AudioAnalysisService.AudioKey($"fp-{int.Parse(songId[3..])}", false, true, 0, default)!;

    private static AudioAnalysis Happy(string songId) => new()
    {
        SongId = songId, AudioKey = KeyOf(songId), Version = "1", Happy = 0.9, Sad = 0.05, Relaxed = 0.3, Aggressive = 0.1, Party = 0.5, Danceable = 0.6, Voice = 0.9,
    };

    private static AudioAnalysis Sad(string songId) => new()
    {
        SongId = songId, AudioKey = KeyOf(songId), Version = "1", Happy = 0.1, Sad = 0.9, Relaxed = 0.9, Aggressive = 0.01, Party = 0.05, Danceable = 0.2, Voice = 0.9,
    };

    [Fact]
    public async Task AMoodPlaylistIsListedOnceEnoughSongsFitIt()
    {
        using var app = new SubsonicTestHost();
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            // 12 happy songs (enough for "Gute Laune"), 3 sad ones (too few for "Melancholisch"), one that failed.
            db.AudioAnalyses.AddRange(Enumerable.Range(1, 12).Select(i => Happy($"tr-{i:00}")));
            db.AudioAnalyses.AddRange(Enumerable.Range(13, 3).Select(i => Sad($"tr-{i:00}")));
            db.AudioAnalyses.Add(new AudioAnalysis { SongId = "tr-16", AudioKey = "k", Version = "1", Happy = 1, Error = "damaged" });
            await db.SaveChangesAsync();
        }
        await app.SeedAsync(Enumerable.Range(1, 20).Select(Song));

        var playlists = (await app.CallAsync("getPlaylists")).GetProperty("playlists").GetProperty("playlist").EnumerateArray().ToList();
        var names = playlists.Select(p => p.GetProperty("name").GetString()).ToList();

        Assert.Equal(["Alle", "Noch nie gespielt", "Favoriten", "Gute Laune"], names);
        var goodMood = playlists[3];
        Assert.Equal(SmartPlaylists.Prefix + "stimmung-gute-laune", goodMood.GetProperty("id").GetString());
        Assert.Equal(12, goodMood.GetProperty("songCount").GetInt32());
        Assert.True(goodMood.GetProperty("readonly").GetBoolean());

        // Not listed, but still reachable by its ID.
        var sad = (await app.CallAsync("getPlaylist", $"id={SmartPlaylists.Prefix}stimmung-melancholisch")).GetProperty("playlist");
        Assert.Equal(["tr-13", "tr-14", "tr-15"], sad.GetProperty("entry").EnumerateArray().Select(e => e.GetProperty("id").GetString()).Order());
    }

    [Fact]
    public void EveryMoodHasACover()
    {
        foreach (var playlist in SmartPlaylists.MoodPlaylists)
        {
            var slug = playlist.Id[SmartPlaylists.Prefix.Length..];
            var root = Path.Combine(AppContext.BaseDirectory, "..", "..", "..", "..", "..");
            Assert.True(File.Exists(Path.Combine(root, "src", "MusicManager.Web", "wwwroot", "playlist-covers", $"{slug}.png")), slug);
            Assert.True(File.Exists(Path.Combine(root, "docs", "playlist-covers", $"{slug}.svg")), slug);
        }
    }

    /// <summary>Answers like the analyzer service: a result per file, 422 for files named "broken".</summary>
    private sealed class FakeAnalyzer : HttpMessageHandler
    {
        public string Version { get; set; } = "1";
        public bool Down { get; set; }
        public int Analyzed { get; private set; }
        public int Requests { get; private set; }

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            if (Down) throw new HttpRequestException("connection refused");
            if (request.RequestUri!.AbsolutePath == "/health") return Json(new { status = "ok", version = Version });

            Assert.Equal("ext=m4a", request.RequestUri.Query.TrimStart('?'));
            Requests++;
            var body = Encoding.UTF8.GetString(await request.Content!.ReadAsByteArrayAsync(ct));
            if (body == "broken") return Json(new { error = "cannot decode" }, HttpStatusCode.UnprocessableEntity);
            if (body == "truncated") return Json(new { error = "body incomplete" }, HttpStatusCode.BadRequest);
            // The analyzer restarted in the middle of this song; it answers again afterwards.
            if (body == "crash") throw new HttpRequestException("connection reset");
            if (body == "upgrade" && Version == "1")
            {
                Version = "2"; // the image was updated while this song was sent
                throw new HttpRequestException("connection reset");
            }
            if (body == "crash-down")
            {
                Down = true;
                throw new HttpRequestException("connection reset");
            }
            Analyzed++;
            return Json(new
            {
                version = Version, duration = 100, bpm = 128, happy = 0.9, sad = 0.1, relaxed = 0.2, aggressive = 0.1, party = 0.9, danceable = 0.95,
                voice = 0.9, acoustic = 0.1, electronic = 0.8, approachability = 0.7, engagement = 0.8,
                genres = new[] { new { name = "Electronic---House", score = 0.6 } },
            });
        }

        private static HttpResponseMessage Json(object body, HttpStatusCode status = HttpStatusCode.OK) =>
            new(status) { Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json") };
    }

    private static AudioAnalysisService Service(SubsonicTestHost app, FakeAnalyzer fake) =>
        new(app.Get<IDbContextFactory<AppDbContext>>(),
            new AnalyzerClient(new HttpClient(fake), Options.Create(new MusicManagerOptions { AnalyzerUrl = "http://analyzer:8090" })),
            app.Get<LibraryIndexer>(), app.Get<SettingsService>(), app.Get<Storage>(), app.Get<PipelineNotifier>(),
            NullLogger<AudioAnalysisService>.Instance);

    private static async Task<Dictionary<string, AudioAnalysis>> AnalysesAsync(SubsonicTestHost app)
    {
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        return await db.AudioAnalyses.AsNoTracking().ToDictionaryAsync(a => a.SongId);
    }

    [Fact]
    public async Task ThePassAnalyzesOnlyWhatIsNewOrChanged()
    {
        using var app = new SubsonicTestHost();
        var songs = Enumerable.Range(1, 3).Select(Song).ToList();
        await app.SeedAsync(songs);
        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, s.SongId == "tr-03" ? "broken" : "audio");
        }

        var fake = new FakeAnalyzer();
        var service = Service(app, fake);

        Assert.True(await service.PassAsync(CancellationToken.None));
        var analyses = await AnalysesAsync(app);
        Assert.Equal(2, fake.Analyzed);
        Assert.Equal(3, analyses.Count);
        Assert.Equal(128, analyses["tr-01"].Bpm);
        Assert.Equal("Electronic---House", Assert.Single(analyses["tr-01"].Genres).Name);
        Assert.Equal("cannot decode", analyses["tr-03"].Error);
        Assert.Equal(new AudioAnalysisState(true, false, 3, 3, 2, 1, 3, null), service.State);

        // Nothing changed: nothing to do, the damaged file is not tried again.
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(2, fake.Analyzed);

        // New audio for tr-02 (new fingerprint) and tr-01 left the library.
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            await db.Library.Where(e => e.SongId == "tr-02").ExecuteUpdateAsync(u => u.SetProperty(e => e.Fingerprint, "fp-new"));
            await db.Library.Where(e => e.SongId == "tr-01").ExecuteDeleteAsync();
        }

        Assert.True(await service.PassAsync(CancellationToken.None));
        analyses = await AnalysesAsync(app);
        Assert.Equal(3, fake.Analyzed);
        Assert.Equal(["tr-02", "tr-03"], analyses.Keys.Order());

        // A new analysis version analyzes everything again, the damaged file included.
        fake.Version = "2";
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(4, fake.Analyzed);
        Assert.All((await AnalysesAsync(app)).Values, a => Assert.Equal("2", a.Version));
    }

    [Fact]
    public async Task AnUnreachableServiceIsReportedAndNothingIsStored()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        var service = Service(app, new FakeAnalyzer { Down = true });

        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.StartsWith("Audioanalyse nicht erreichbar", service.State.Error);
        Assert.Empty(await AnalysesAsync(app));
    }

    [Fact]
    public async Task ASongThatFailsInTheServiceDoesNotHoldUpTheOthers()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        // Newest first: tr-03 (crash) comes before tr-02 and tr-01.
        var songs = Enumerable.Range(1, 3).Select(i => { var s = Song(i); s.AddedAt = DateTimeOffset.UtcNow.AddMinutes(i); return s; }).ToList();
        await app.SeedAsync(songs);
        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, s.SongId == "tr-03" ? "crash" : "audio");
        }

        var fake = new FakeAnalyzer();
        var service = Service(app, fake);

        // The others are analyzed; tr-03 stays pending (not done) and is tried again in the next passes.
        Assert.False(await service.PassAsync(CancellationToken.None));
        var analyses = await AnalysesAsync(app);
        Assert.Equal(2, fake.Analyzed);
        Assert.Equal(["tr-01", "tr-02"], analyses.Keys.Order());

        // Left out after a few attempts, then the pass is done; never stored as failed.
        for (var i = 1; i < AudioAnalysisService.MaxServiceFailures; i++)
            Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.DoesNotContain("tr-03", (await AnalysesAsync(app)).Keys);

        // "Audioanalyse jetzt prüfen" tries it again; this time it works.
        await File.WriteAllTextAsync(Path.Combine(app.LibraryRoot, songs[2].RelativePath), "audio");
        service.RunNow();
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Null((await AnalysesAsync(app))["tr-03"].Error);
        Assert.Equal(3, fake.Analyzed);
    }

    [Fact]
    public async Task ABrokenServiceThatStillAnswersHealthStopsThePassAndMarksNothing()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        var songs = Enumerable.Range(1, 8).Select(Song).ToList();
        await app.SeedAsync(songs);
        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, "crash");
        }

        var fake = new FakeAnalyzer();
        var service = Service(app, fake);
        for (var i = 0; i < 3 * AudioAnalysisService.MaxServiceFailures; i++) // a long outage
            Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.StartsWith("Audioanalyse gestört", service.State.Error);
        Assert.False(service.State.Running);
        Assert.Empty(await AnalysesAsync(app));

        // Repaired: everything is analyzed.
        foreach (var s in songs) await File.WriteAllTextAsync(Path.Combine(app.LibraryRoot, s.RelativePath), "audio");
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(8, fake.Analyzed);
    }

    [Fact]
    public async Task OnlyAnUndecodableFileIsStoredAsFailedNotACutOffUpload()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        var path = Path.Combine(app.LibraryRoot, Song(1).RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllTextAsync(path, "truncated");

        Assert.False(await Service(app, new FakeAnalyzer()).PassAsync(CancellationToken.None));
        Assert.Empty(await AnalysesAsync(app));
    }

    [Fact]
    public async Task ALibraryThatIsAwayStopsThePassAndLeavesNoSongOut()
    {
        using var app = new SubsonicTestHost();
        var songs = Enumerable.Range(1, 8).Select(Song).ToList();
        await app.SeedAsync(songs); // no files: the share is away
        var fake = new FakeAnalyzer();
        var service = Service(app, fake);

        for (var i = 0; i < 3 * AudioAnalysisService.MaxServiceFailures; i++) // a long outage
            Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.StartsWith("Bibliothek nicht lesbar", service.State.Error);

        // Back: every song is analyzed, none was left out.
        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, "audio");
        }

        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(8, fake.Analyzed);
    }

    [Fact]
    public async Task AnEmptyFileIsStoredAsFailedWithoutAnUpload()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        var path = Path.Combine(app.LibraryRoot, Song(1).RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllBytesAsync(path, []);
        var fake = new FakeAnalyzer();

        Assert.True(await Service(app, fake).PassAsync(CancellationToken.None));
        Assert.Equal("empty file", (await AnalysesAsync(app))["tr-01"].Error);
        Assert.Equal(0, fake.Analyzed);
    }

    [Fact]
    public async Task AnAlbumThatStopsThePassIsTakenLastSoTheOlderSongsGetTheirTurn()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        // Newest first: five new songs the service fails on (one album), then an older one that works.
        var songs = Enumerable.Range(1, 6).Select(i => { var s = Song(i); s.AddedAt = DateTimeOffset.UtcNow.AddMinutes(i); return s; }).ToList();
        await app.SeedAsync(songs);
        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, s.SongId == "tr-01" ? "audio" : "crash");
        }

        var fake = new FakeAnalyzer();
        var service = Service(app, fake);
        // The album stops the first pass before anything worked: could be the service, nothing counted.
        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Equal(0, fake.Analyzed);

        // The next pass takes the album last: the older song is analyzed, the album still fails (not done).
        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Equal(["tr-01"], (await AnalysesAsync(app)).Keys);

        // "Audioanalyse jetzt prüfen" tries the album again.
        foreach (var s in songs) await File.WriteAllTextAsync(Path.Combine(app.LibraryRoot, s.RelativePath), "audio");
        service.RunNow();
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(6, (await AnalysesAsync(app)).Count);
    }

    [Fact]
    public async Task AnalysesOfReallyRemovedSongsGoAfterTheGracePeriod()
    {
        using var app = new SubsonicTestHost();
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            db.AudioAnalyses.AddRange(Enumerable.Range(1, 20).Select(i => Happy($"tr-{i:00}")));
            await db.SaveChangesAsync();
        }

        await app.SeedAsync([Song(1)]);
        var service = Service(app, new FakeAnalyzer());
        await service.PassAsync(CancellationToken.None);
        Assert.Equal(20, (await AnalysesAsync(app)).Count);

        var grace = AudioAnalysisService.OrphanGrace;
        try
        {
            AudioAnalysisService.OrphanGrace = TimeSpan.Zero;
            await service.PassAsync(CancellationToken.None);
            Assert.Equal(["tr-01"], (await AnalysesAsync(app)).Keys);
        }
        finally
        {
            AudioAnalysisService.OrphanGrace = grace;
        }
    }

    [Fact]
    public async Task ARetryAskedForByHandHoldsUntilAPassGetsThrough()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        var path = Path.Combine(app.LibraryRoot, Song(1).RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllTextAsync(path, "broken");
        var fake = new FakeAnalyzer();
        var service = Service(app, fake);
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.NotNull((await AnalysesAsync(app))["tr-01"].Error);

        // "Jetzt prüfen" while the service restarts: the pass fails, the retry is not forgotten.
        await File.WriteAllTextAsync(path, "audio");
        service.RunNow();
        fake.Down = true;
        Assert.False(await service.PassAsync(CancellationToken.None));
        fake.Down = false;
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Null((await AnalysesAsync(app))["tr-01"].Error);
    }

    [Fact]
    public async Task TheCatalogTakesUpAnalysesStoredAfterItWasBuilt()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync(Enumerable.Range(1, 12).Select(Song));
        static List<string?> Names(JsonElement r) =>
            r.GetProperty("playlists").GetProperty("playlist").EnumerateArray().Select(p => p.GetProperty("name").GetString()).ToList();
        Assert.DoesNotContain("Gute Laune", Names(await app.CallAsync("getPlaylists")));

        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            db.AudioAnalyses.AddRange(Enumerable.Range(1, 12).Select(i => Happy($"tr-{i:00}")));
            await db.SaveChangesAsync();
        }

        // The index did not change; only the analysis service says new analyses are there.
        app.Get<AudioAnalysisService>().PublishCatalog();
        Assert.Contains("Gute Laune", Names(await app.CallAsync("getPlaylists")));
    }

    [Fact]
    public async Task JetztPruefenTriesAFailedSongOnceEvenIfThePassDoesNotGetThrough()
    {
        using var app = new SubsonicTestHost();
        var broken = Song(1);
        var waiting = Song(2);
        waiting.Fingerprint = null; // still being fingerprinted: no pass gets fully through
        await app.SeedAsync([broken, waiting]);
        foreach (var s in new[] { broken, waiting })
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, "broken");
        }

        var fake = new FakeAnalyzer();
        var service = Service(app, fake);
        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Equal(1, fake.Requests);

        service.RunNow();
        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Equal(2, fake.Requests); // tried again once, not in every pass
    }

    [Fact]
    public async Task NewAudioTakesTheSongOutOfTheMoodsUntilItIsAnalyzedAgain()
    {
        using var app = new SubsonicTestHost();
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            db.AudioAnalyses.Add(Happy("tr-01"));
            await db.SaveChangesAsync();
        }

        var song = Song(1);
        song.Fingerprint = "fp-new";
        await app.SeedAsync([song]);

        // The service is down, but the old analysis no longer describes the audio.
        Assert.False(await Service(app, new FakeAnalyzer { Down = true }).PassAsync(CancellationToken.None));
        Assert.Empty(await AnalysesAsync(app));
    }

    [Fact]
    public async Task AnEmptiedLibraryKeepsTheAnalyses()
    {
        using var app = new SubsonicTestHost();
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            db.AudioAnalyses.AddRange(Enumerable.Range(1, 20).Select(i => Happy($"tr-{i:00}")));
            await db.SaveChangesAsync();
        }

        // The share is away: the index is empty, and later only one song of twenty came back so far.
        var away = Service(app, new FakeAnalyzer());
        Assert.True(await away.PassAsync(CancellationToken.None));
        Assert.Equal(20, (await AnalysesAsync(app)).Count);
        // Kept, but not counted as analyzed songs of the library.
        Assert.Equal((0, 0), (away.State.Analyzed, away.State.Songs));
        await app.SeedAsync([Song(1)]);
        await Service(app, new FakeAnalyzer()).PassAsync(CancellationToken.None);
        Assert.Equal(20, (await AnalysesAsync(app)).Count);
    }

    [Fact]
    public async Task AFewSongsOfALibraryThatIsAwayAreNotLeftOut()
    {
        using var app = new SubsonicTestHost();
        var songs = Enumerable.Range(1, 3).Select(Song).ToList();
        await app.SeedAsync(songs); // the share is away: the library folder is empty
        var fake = new FakeAnalyzer();
        var service = Service(app, fake);
        for (var i = 0; i < 3 * AudioAnalysisService.MaxServiceFailures; i++)
            Assert.False(await service.PassAsync(CancellationToken.None));

        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, "audio");
        }

        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(3, fake.Analyzed);
    }

    [Fact]
    public async Task AFileThatStaysUnreadableIsLeftOutAfterAFewPasses()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        // The library is there (it has content), only this file is missing.
        await File.WriteAllTextAsync(Path.Combine(app.LibraryRoot, "other.txt"), "x");
        var service = Service(app, new FakeAnalyzer());

        for (var i = 0; i < AudioAnalysisService.MaxServiceFailures; i++)
            Assert.False(await service.PassAsync(CancellationToken.None));
        // Left out now: the pass is done and does not come back every few minutes.
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Empty(await AnalysesAsync(app));
    }

    [Fact]
    public async Task AnUnreadableLibraryFileIsNotStoredAsFailed()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]); // no file on disk: the share is away
        var fake = new FakeAnalyzer();
        var service = Service(app, fake);

        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Empty(await AnalysesAsync(app));

        var path = Path.Combine(app.LibraryRoot, Song(1).RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllTextAsync(path, "audio");
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Null((await AnalysesAsync(app))["tr-01"].Error);
    }

    [Fact]
    public async Task ASongThatBringsTheServiceDownIsLeftOutAfterAFewPasses()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        // Newest first: tr-02 (takes the service down) comes before tr-01.
        var songs = Enumerable.Range(1, 2).Select(i => { var s = Song(i); s.AddedAt = DateTimeOffset.UtcNow.AddMinutes(i); return s; }).ToList();
        await app.SeedAsync(songs);
        foreach (var s in songs)
        {
            var path = Path.Combine(app.LibraryRoot, s.RelativePath);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            await File.WriteAllTextAsync(path, s.SongId == "tr-02" ? "crash-down" : "audio");
        }

        var fake = new FakeAnalyzer();
        var service = Service(app, fake);
        for (var i = 0; i < AudioAnalysisService.MaxServiceFailures; i++)
        {
            fake.Down = false; // restarted between the passes
            Assert.False(await service.PassAsync(CancellationToken.None));
        }

        fake.Down = false;
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(["tr-01"], (await AnalysesAsync(app)).Keys);
    }

    [Fact]
    public async Task AnUpdatedServiceStartsThePassOverWithoutBlamingTheSong()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        var path = Path.Combine(app.LibraryRoot, Song(1).RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllTextAsync(path, "upgrade");
        var fake = new FakeAnalyzer();
        var service = Service(app, fake);

        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Null(service.State.Error);
        // Next pass with version 2: the song is analyzed, nothing counted against it.
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal("2", (await AnalysesAsync(app))["tr-01"].Version);
    }

    [Fact]
    public async Task AServiceThatStaysDownStopsThePass()
    {
        AudioAnalysisService.HealthRetryDelay = TimeSpan.Zero;
        using var app = new SubsonicTestHost();
        await app.SeedAsync([Song(1)]);
        var path = Path.Combine(app.LibraryRoot, Song(1).RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllTextAsync(path, "crash-down");
        var service = Service(app, new FakeAnalyzer());

        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.StartsWith("Audioanalyse nicht erreichbar", service.State.Error);
        Assert.Empty(await AnalysesAsync(app));
        // Nothing stored: the catalog is not rebuilt for it.
        Assert.Equal(0, service.Version);
    }

    [Fact]
    public async Task SongsWaitingForTheirFingerprintMakeThePassTryAgain()
    {
        using var app = new SubsonicTestHost();
        var song = Song(1);
        song.Fingerprint = null;
        await app.SeedAsync([song]);
        var path = Path.Combine(app.LibraryRoot, song.RelativePath);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        await File.WriteAllTextAsync(path, "audio");
        var fake = new FakeAnalyzer();
        var service = Service(app, fake);

        // Not done: the fingerprint pass does not change the index version, so the service has to come back by itself.
        Assert.False(await service.PassAsync(CancellationToken.None));
        Assert.Equal(0, fake.Analyzed);

        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
            await db.Library.ExecuteUpdateAsync(u => u.SetProperty(e => e.Fingerprint, "fp-1"));
        Assert.True(await service.PassAsync(CancellationToken.None));
        Assert.Equal(1, fake.Analyzed);
    }

    [Fact]
    public async Task SwitchingOffTheAudioGenresChangesTheRulesVersionTheDefaultDoesNot()
    {
        using var app = new SubsonicTestHost();
        var settings = app.Get<SettingsService>();
        var before = await settings.GetRulesVersionAsync();
        var s = await settings.GetCopyAsync();
        Assert.True(s.UseAudioGenres);
        s.UseAudioGenres = false;
        await settings.SaveAsync(s);

        Assert.NotEqual(before, await settings.GetRulesVersionAsync());
    }

    [Fact]
    public void TheAudioKeyFollowsTheFingerprint()
    {
        var now = DateTime.UtcNow;
        Assert.Equal(AudioAnalysisService.AudioKey("fp", false, true, 1, now), AudioAnalysisService.AudioKey("fp", false, true, 2, now.AddDays(1)));
        Assert.NotEqual(AudioAnalysisService.AudioKey("fp", false, true, 1, now), AudioAnalysisService.AudioKey("fp2", false, true, 1, now));
        // Being fingerprinted: wait. Fingerprinting off or failed: the file stands in.
        Assert.Null(AudioAnalysisService.AudioKey(null, false, true, 1, now));
        Assert.Equal($"file:1:{now.Ticks}", AudioAnalysisService.AudioKey(null, true, true, 1, now));
        Assert.Equal($"file:1:{now.Ticks}", AudioAnalysisService.AudioKey(null, false, false, 1, now));
    }
}
