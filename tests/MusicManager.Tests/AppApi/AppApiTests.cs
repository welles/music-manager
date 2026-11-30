using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Catalog;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The app's own API under /api/v1.</summary>
public class AppApiTests
{
    private static async Task<SubsonicTestHost> StartAsync()
    {
        var app = new SubsonicTestHost();
        await app.SeedAsync(Enumerable.Range(1, 3).Select(t => new LibraryEntry
        {
            RelativePath = $"Artist/Album/{t}.m4a", SongId = $"tr-{t}", Title = $"Song {t}", Artist = "Artist", Artists = ["Artist"],
            AlbumArtist = "Artist", AlbumArtists = ["Artist"], Album = "Album", TrackNumber = t, DurationSeconds = 200, FileSize = 1000,
            AddedAt = DateTimeOffset.UtcNow, ReplayGainTrackGain = t == 1 ? -7.5 : null, ReplayGainTrackPeak = t == 1 ? 0.98 : null,
        }));
        return app;
    }

    private static HttpClient Client(SubsonicTestHost app, string? key = SubsonicTestHost.AppKey)
    {
        var client = app.CreateClient();
        if (key != null) client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", key);
        client.DefaultRequestHeaders.Add("X-Client-Name", "Test-App");
        return client;
    }

    private static async Task<JsonElement> GetAsync(HttpClient client, string url)
    {
        var response = await client.GetAsync(url);
        Assert.True(response.StatusCode == HttpStatusCode.OK, $"{url}: {response.StatusCode} {await response.Content.ReadAsStringAsync()}");
        return await response.Content.ReadFromJsonAsync<JsonElement>();
    }

    private static async Task<List<PlayEvent>> EventsAsync(SubsonicTestHost app)
    {
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        return await db.PlayEvents.AsNoTracking().OrderBy(e => e.Id).ToListAsync();
    }

    [Fact]
    public async Task NeedsTheAppKey()
    {
        using var app = await StartAsync();
        Assert.Equal(HttpStatusCode.Unauthorized, (await Client(app, null).GetAsync("/api/v1/info")).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await Client(app, "wrong").GetAsync("/api/v1/info")).StatusCode);
        // The Subsonic key is not the app key.
        Assert.Equal(HttpStatusCode.Unauthorized, (await Client(app, SubsonicTestHost.Key).GetAsync("/api/v1/info")).StatusCode);
        var error = await (await Client(app, null).GetAsync("/api/v1/artists")).Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("Invalid API key", error.GetProperty("error").GetString());

        var info = await GetAsync(Client(app), "/api/v1/info");
        Assert.Equal(1, info.GetProperty("apiVersion").GetInt32());
        // The commit the server was built from; a local build (as in the tests) is "dev".
        Assert.Equal("dev", info.GetProperty("serverVersion").GetString());
        // No APK in this build: no app version.
        Assert.False(info.TryGetProperty("app", out _));
    }

    [Fact]
    public async Task BrowsesTheLibrary()
    {
        using var app = await StartAsync();
        var client = Client(app);

        var artist = Assert.Single((await GetAsync(client, "/api/v1/artists")).EnumerateArray());
        Assert.Equal("Artist", artist.GetProperty("name").GetString());
        var albums = (await GetAsync(client, $"/api/v1/artists/{artist.GetProperty("id").GetString()}")).GetProperty("albums");
        var albumId = Assert.Single(albums.EnumerateArray()).GetProperty("id").GetString();
        Assert.Equal(albumId, Assert.Single((await GetAsync(client, "/api/v1/albums?sort=newest")).EnumerateArray()).GetProperty("id").GetString());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/albums?sort=nonsense")).StatusCode);

        var album = await GetAsync(client, $"/api/v1/albums/{albumId}");
        var songs = album.GetProperty("songs").EnumerateArray().ToList();
        Assert.Equal(["Song 1", "Song 2", "Song 3"], songs.Select(s => s.GetProperty("title").GetString()));
        var gain = songs[0].GetProperty("replayGain");
        Assert.Equal(-7.5, gain.GetProperty("trackGain").GetDouble());
        Assert.Equal(0.98, gain.GetProperty("trackPeak").GetDouble());
        Assert.False(songs[1].TryGetProperty("replayGain", out _));
        Assert.Equal(200, songs[0].GetProperty("duration").GetInt32());

        var found = await GetAsync(client, "/api/v1/search?q=song%202");
        Assert.Equal("tr-2", Assert.Single(found.GetProperty("songs").EnumerateArray()).GetProperty("id").GetString());
        Assert.Empty(found.GetProperty("artists").EnumerateArray());

        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/api/v1/albums/al-missing")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/api/v1/songs/tr-missing")).StatusCode);
    }

    [Fact]
    public async Task ListsPlaylists()
    {
        using var app = await StartAsync();
        var client = Client(app);
        await app.Get<PlaylistStore>().CreateAsync("Mine", ["tr-2", "tr-1"]);

        var playlists = (await GetAsync(client, "/api/v1/playlists")).EnumerateArray().ToList();
        Assert.Equal(["Alle", "Noch nie gespielt", "Favoriten", "Mine"], playlists.Select(p => p.GetProperty("name").GetString()));
        Assert.All(playlists.Take(3), p => Assert.Equal("smart", p.GetProperty("kind").GetString()));
        Assert.True(playlists[0].GetProperty("readonly").GetBoolean());
        Assert.Equal("user", playlists[3].GetProperty("kind").GetString());

        var all = await GetAsync(client, $"/api/v1/playlists/{playlists[0].GetProperty("id").GetString()}");
        Assert.Equal(3, all.GetProperty("songs").GetArrayLength());
        var mine = await GetAsync(client, $"/api/v1/playlists/{playlists[3].GetProperty("id").GetString()}");
        Assert.Equal(["tr-2", "tr-1"], mine.GetProperty("songs").EnumerateArray().Select(s => s.GetProperty("id").GetString()));
    }

    [Fact]
    public async Task FavoritesAreNoReports()
    {
        using var app = await StartAsync();
        var client = Client(app);

        Assert.Equal(HttpStatusCode.NotFound, (await client.PutAsync("/api/v1/favorites/tr-missing", null)).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsync("/api/v1/songs/tr-missing/report", null)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsync("/api/v1/favorites/tr-1", null)).StatusCode);
        Assert.True((await GetAsync(client, "/api/v1/songs/tr-1")).GetProperty("starred").GetBoolean());
        // Unstarred right away, in the app this is no report (unlike a quick unstar from Symfonium).
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync("/api/v1/favorites/tr-1")).StatusCode);
        Assert.False((await GetAsync(client, "/api/v1/songs/tr-1")).GetProperty("starred").GetBoolean());
        Assert.Equal(0, await app.Get<SongReportService>().CountOpenAsync());
        Assert.Equal([PlayEventKind.Starred, PlayEventKind.Unstarred], (await EventsAsync(app)).Select(e => e.Kind));
        Assert.All(await EventsAsync(app), e => Assert.Equal("Test-App", e.Client));
        Assert.Equal(HttpStatusCode.NotFound, (await client.PutAsync("/api/v1/favorites/nonsense", null)).StatusCode);
    }

    [Fact]
    public async Task ReportsCanCarryANoteAndBeTakenBack()
    {
        using var app = await StartAsync();
        var client = Client(app);

        var first = await (await client.PostAsJsonAsync("/api/v1/songs/tr-1/report", new { note = "Knackser bei 1:20" }))
            .Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(1, first.GetProperty("count").GetInt32());
        Assert.Equal("Knackser bei 1:20", first.GetProperty("note").GetString());
        // The song now shows its open report (the app's filled flag); others do not.
        Assert.True((await GetAsync(client, "/api/v1/songs/tr-1")).GetProperty("reported").GetBoolean());
        Assert.False((await GetAsync(client, "/api/v1/songs/tr-2")).GetProperty("reported").GetBoolean());
        // Reported again (from the car, without a note): the same report counts up.
        var second = await (await client.PostAsync("/api/v1/songs/tr-1/report", null)).Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(first.GetProperty("id").GetInt32(), second.GetProperty("id").GetInt32());
        Assert.Equal(2, second.GetProperty("count").GetInt32());
        var third = await (await client.PostAsJsonAsync("/api/v1/songs/tr-1/report", new { note = "Falsche Version" }))
            .Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal("Knackser bei 1:20\nFalsche Version", third.GetProperty("note").GetString());
        Assert.Equal(3, (await EventsAsync(app)).Count(e => e.Kind == PlayEventKind.Reported));

        // "Rückgängig": counts down, and the last one removes the report.
        var id = third.GetProperty("id").GetInt32();
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/reports/{id}")).StatusCode);
        Assert.Equal(2, Assert.Single(await app.Get<SongReportService>().GetAsync()).Count);
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/reports/{id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/reports/{id}")).StatusCode);
        Assert.Empty(await app.Get<SongReportService>().GetAsync());
        Assert.False((await GetAsync(client, "/api/v1/songs/tr-1")).GetProperty("reported").GetBoolean());
        Assert.Equal(HttpStatusCode.NotFound, (await client.DeleteAsync($"/api/v1/reports/{id}")).StatusCode);
        Assert.DoesNotContain(await EventsAsync(app), e => e.Kind == PlayEventKind.Reported);
    }

    [Fact]
    public async Task PlaysAreCountedAndRecorded()
    {
        using var app = await StartAsync();
        var client = Client(app);

        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-1", @event = "started" })).StatusCode);
        Assert.Equal(0, (await GetAsync(client, "/api/v1/songs/tr-1")).GetProperty("playCount").GetInt32());
        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-1", @event = "played" })).StatusCode);
        Assert.Equal(1, (await GetAsync(client, "/api/v1/songs/tr-1")).GetProperty("playCount").GetInt32());
        Assert.Equal([PlayEventKind.Started, PlayEventKind.Played], (await EventsAsync(app)).Select(e => e.Kind));
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-1", @event = "other" })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/plays", new { @event = "played" })).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsJsonAsync("/api/v1/plays", new { songId = "tr-missing", @event = "played" })).StatusCode);
    }

    [Fact]
    public async Task StreamsTheFileAndItsCover()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("A/B/1.m4a", new TagSet { Title = "One", Artist = "A", Artists = ["A"], Album = "B", AlbumArtist = "A", AlbumArtists = ["A"] });
        await app.ScanAsync();
        var songId = (await app.EntryAsync("A/B/1.m4a"))!.SongId;
        var client = Client(app);

        var response = await client.GetAsync($"/api/v1/songs/{songId}/stream");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("audio/mp4", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal(new FileInfo(Path.Combine(app.LibraryRoot, "A/B/1.m4a")).Length, (await response.Content.ReadAsByteArrayAsync()).Length);

        var range = new HttpRequestMessage(HttpMethod.Get, $"/api/v1/songs/{songId}/stream");
        range.Headers.Range = new RangeHeaderValue(0, 9);
        Assert.Equal(HttpStatusCode.PartialContent, (await client.SendAsync(range)).StatusCode);

        // The fixture has no cover; a smart playlist has its fixed picture.
        var missing = await client.GetAsync($"/api/v1/covers/{songId}");
        Assert.Equal(HttpStatusCode.NotFound, missing.StatusCode);
        Assert.True(missing.Headers.CacheControl?.NoStore, "a missing cover must not stay in the app's image cache");
        var cover = await client.GetAsync($"/api/v1/covers/{SmartPlaylists.All.Id}");
        Assert.Equal(HttpStatusCode.OK, cover.StatusCode);
        Assert.Equal("image/png", cover.Content.Headers.ContentType?.MediaType);
    }

    [Fact]
    public async Task OffersTheApkOfTheImage()
    {
        using var app = await StartAsync();
        Directory.CreateDirectory(app.AppRoot);
        await File.WriteAllBytesAsync(Path.Combine(app.AppRoot, "music-manager.apk"), new byte[1234]);
        await File.WriteAllTextAsync(Path.Combine(app.AppRoot, "version.json"), """{"versionCode": 42, "versionName": "abc1234"}""");
        var client = Client(app);

        var info = (await GetAsync(client, "/api/v1/info")).GetProperty("app");
        Assert.Equal(42, info.GetProperty("versionCode").GetInt32());
        Assert.Equal("abc1234", info.GetProperty("versionName").GetString());
        Assert.Equal(1234, info.GetProperty("size").GetInt64());

        var apk = await client.GetAsync("/api/v1/app/apk");
        Assert.Equal("application/vnd.android.package-archive", apk.Content.Headers.ContentType?.MediaType);
        Assert.Equal(1234, (await apk.Content.ReadAsByteArrayAsync()).Length);
        // The web app's link for the first install needs no app key (Cloudflare Access protects it).
        Assert.Equal(HttpStatusCode.OK, (await Client(app, null).GetAsync("/app/music-manager.apk")).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await Client(app, null).GetAsync("/api/v1/app/apk")).StatusCode);
    }

    [Fact]
    public async Task OtherEndpointsKeepTheirJson()
    {
        // The app API leaves out absent values; the scripts' /api/status still sends them as null.
        await using var app = await StartAsync();
        var status = await app.CreateClient().GetFromJsonAsync<JsonElement>("/api/status");
        Assert.True(status.TryGetProperty("activity", out var activity), status.ToString());
        Assert.Equal(JsonValueKind.Null, activity.ValueKind);
    }
}
