using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The app's management views: overview and statistics.</summary>
public class AppAdminTests
{
    private static async Task<(SubsonicTestHost App, HttpClient Client)> StartAsync()
    {
        var app = new SubsonicTestHost();
        await app.SeedAsync(Enumerable.Range(1, 2).Select(t => new LibraryEntry
        {
            RelativePath = $"Artist/Album/{t}.m4a", SongId = $"tr-{t}", Title = $"Song {t}", Artist = "Artist", Artists = ["Artist"],
            AlbumArtist = "Artist", AlbumArtists = ["Artist"], Album = "Album", TrackNumber = t, DurationSeconds = 200, FileSize = 1000,
            AddedAt = DateTimeOffset.UtcNow,
        }));
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        return (app, client);
    }

    [Fact]
    public async Task OverviewCountsTheStagesAndListsRecentFiles()
    {
        var (app, client) = await StartAsync();
        using var _ = app;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var group = new InboxGroup { RelativeFolder = "dl", Open = false };
            db.Files.AddRange(
                new TrackFile { RelativePath = "dl/a.m4a", Group = group, Status = FileStatus.NeedsReview, OriginalTags = new TagSet { Title = "A", Artist = "X" } },
                new TrackFile { RelativePath = "dl/b.m4a", Group = group, Status = FileStatus.Done, FinalTags = new TagSet { Title = "B" } },
                new TrackFile { RelativePath = "dl/c.m4a", Group = group, Status = FileStatus.Done });
            await db.SaveChangesAsync();
        }

        var overview = await client.GetFromJsonAsync<JsonElement>("/api/v1/overview");
        var tiles = overview.GetProperty("tiles").EnumerateArray().ToDictionary(t => t.GetProperty("key").GetString()!, t => t.GetProperty("count").GetInt32());
        Assert.Equal(1, tiles["review"]);
        Assert.Equal(2, tiles["done"]);
        Assert.Equal(0, tiles["errors"]);
        var recent = overview.GetProperty("recent").EnumerateArray().ToList();
        Assert.Equal(3, recent.Count);
        Assert.Contains(recent, f => f.GetProperty("title").GetString() == "A" && f.GetProperty("statusLabel").GetString() == "Prüfen");
        // Without tags the file name stands in.
        Assert.Contains(recent, f => f.GetProperty("title").GetString() == "c.m4a");
    }

    [Fact]
    public async Task TheFileListFiltersByStatusAndSearches()
    {
        var (app, client) = await StartAsync();
        using var _ = app;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var group = new InboxGroup { RelativeFolder = "dl", Open = false };
            db.Files.AddRange(
                new TrackFile { RelativePath = "dl/a.m4a", Group = group, Status = FileStatus.Waiting },
                new TrackFile { RelativePath = "dl/b.m4a", Group = group, Status = FileStatus.Queued },
                new TrackFile { RelativePath = "dl/c.m4a", Group = group, Status = FileStatus.Done, TargetPath = "Queen/Opera/Bohemian.m4a" },
                new TrackFile { RelativePath = "dl/Die Ärzte - Schrei.m4a", Group = group, Status = FileStatus.Done });
            await db.SaveChangesAsync();
        }

        var all = await client.GetFromJsonAsync<JsonElement>("/api/v1/files");
        Assert.Equal(4, all.GetProperty("files").GetArrayLength());
        Assert.False(all.GetProperty("truncated").GetBoolean());
        var counts = all.GetProperty("statuses").EnumerateArray().ToDictionary(s => s.GetProperty("status").GetString()!, s => s.GetProperty("count").GetInt32());
        Assert.Equal(1, counts["waiting"]);
        Assert.Equal(2, counts["done"]);

        var inbox = await client.GetFromJsonAsync<JsonElement>("/api/v1/files?status=waiting,queued");
        Assert.Equal(["a.m4a", "b.m4a"], inbox.GetProperty("files").EnumerateArray().Select(f => f.GetProperty("fileName").GetString()).Order());
        // The search also finds the target path.
        var found = await client.GetFromJsonAsync<JsonElement>("/api/v1/files?q=bohemian");
        Assert.Equal("c.m4a", Assert.Single(found.GetProperty("files").EnumerateArray()).GetProperty("fileName").GetString());
        // Umlauts ignore case too.
        var umlaut = await client.GetFromJsonAsync<JsonElement>("/api/v1/files?q=%C3%A4rzte&status=done");
        Assert.Equal("Die Ärzte - Schrei.m4a", Assert.Single(umlaut.GetProperty("files").EnumerateArray()).GetProperty("fileName").GetString());
        Assert.Equal(System.Net.HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/files?status=nope")).StatusCode);
        Assert.Equal(System.Net.HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/files?status=3")).StatusCode);
    }

    [Fact]
    public async Task TheInboxCanBeScannedFromTheApp()
    {
        var (app, client) = await StartAsync();
        using var _ = app;
        var scan = await client.PostAsync("/api/v1/inbox/scan?now=true", null);
        Assert.Equal(System.Net.HttpStatusCode.OK, scan.StatusCode);
        Assert.Contains("Warteschlange", (await scan.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("message").GetString());
        // The scan is recorded, as the overview shows.
        Assert.NotEqual(JsonValueKind.Undefined, (await client.GetFromJsonAsync<JsonElement>("/api/v1/overview")).GetProperty("lastScan").ValueKind);
    }

    [Fact]
    public async Task StatisticsShowWhatWasPlayed()
    {
        var (app, client) = await StartAsync();
        using var _ = app;
        Assert.Equal(System.Net.HttpStatusCode.NoContent, (await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-1", @event = "started" })).StatusCode);
        await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-1", @event = "played" });
        await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-2", @event = "started" });

        var stats = await client.GetFromJsonAsync<JsonElement>("/api/v1/statistics?days=7");
        Assert.Equal(1, stats.GetProperty("plays").GetInt32());
        Assert.Equal(200, stats.GetProperty("listeningSeconds").GetInt32());
        Assert.Equal("day", stats.GetProperty("bucketSize").GetString());
        Assert.Equal(7, stats.GetProperty("buckets").GetArrayLength());
        Assert.Equal("tr-1", stats.GetProperty("topPlayed")[0].GetProperty("songId").GetString());
        Assert.Equal("Artist", stats.GetProperty("topArtists")[0].GetProperty("name").GetString());
        // tr-2 was started a moment ago: still playing, not a skip yet.
        Assert.Contains(stats.GetProperty("entries").EnumerateArray(), e => e.GetProperty("kind").GetString() == "playing");

        var all = await client.GetFromJsonAsync<JsonElement>("/api/v1/statistics");
        Assert.Equal(1, all.GetProperty("plays").GetInt32());
        Assert.Equal(System.Net.HttpStatusCode.Unauthorized, (await app.CreateClient().GetAsync("/api/v1/statistics")).StatusCode);
        Assert.Equal(System.Net.HttpStatusCode.Unauthorized, (await app.CreateClient().GetAsync("/api/v1/overview")).StatusCode);
        Assert.Equal(System.Net.HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/statistics?days=2147483647")).StatusCode);
    }
}
