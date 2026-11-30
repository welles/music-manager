using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Core.Catalog;
using MusicManager.Core.Data;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The "Meldungen" page in the app.</summary>
public class AppReportsTests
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
    public async Task ReportsCanBeNotedDoneReopenedAndDeleted()
    {
        var (app, client) = await StartAsync();
        using var _ = app;
        var report = await (await client.PostAsJsonAsync("/api/v1/songs/tr-1/report", new { note = "Knackser" })).Content.ReadFromJsonAsync<JsonElement>();
        var id = report.GetProperty("id").GetInt32();

        var list = await client.GetFromJsonAsync<JsonElement>("/api/v1/reports");
        var item = Assert.Single(list.EnumerateArray());
        Assert.Equal("Song 1", item.GetProperty("song").GetProperty("title").GetString());
        Assert.True(item.GetProperty("song").GetProperty("reported").GetBoolean());

        Assert.Equal(HttpStatusCode.NoContent, (await client.PatchAsJsonAsync($"/api/v1/reports/{id}", new { note = "Falsche Version", resolved = true })).StatusCode);
        var done = (await app.Get<SongReportService>().GetAsync()).Single();
        Assert.Equal("Falsche Version", done.Note);
        Assert.NotNull(done.ResolvedAt);

        Assert.Equal(HttpStatusCode.NoContent, (await client.PatchAsJsonAsync($"/api/v1/reports/{id}", new { resolved = false })).StatusCode);
        Assert.Null((await app.Get<SongReportService>().GetAsync()).Single().ResolvedAt);

        // An empty note removes it; a note longer than the server keeps is refused.
        Assert.Equal(HttpStatusCode.NoContent, (await client.PatchAsJsonAsync($"/api/v1/reports/{id}", new { note = "" })).StatusCode);
        Assert.Null((await app.Get<SongReportService>().GetAsync()).Single().Note);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PatchAsJsonAsync($"/api/v1/reports/{id}", new { note = new string('x', 2001) })).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await app.CreateClient().GetAsync("/api/v1/reports")).StatusCode);

        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/reports/{id}/all")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.DeleteAsync($"/api/v1/reports/{id}/all")).StatusCode);
        Assert.Empty(await app.Get<SongReportService>().GetAsync());
        Assert.Equal(HttpStatusCode.NotFound, (await client.PatchAsJsonAsync($"/api/v1/reports/{id}", new { resolved = true })).StatusCode);
    }

    [Fact]
    public async Task ASongOfTheLibraryGoesToTheTrash()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("A/B/1.m4a", new MusicManager.Core.Model.TagSet { Title = "One", Artist = "A", Artists = ["A"], Album = "B", AlbumArtist = "A", AlbumArtists = ["A"] });
        await app.ScanAsync();
        var songId = (await app.EntryAsync("A/B/1.m4a"))!.SongId!;
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/library/trash", new { songIds = Array.Empty<string>() })).StatusCode);
        var result = await (await client.PostAsJsonAsync("/api/v1/library/trash", new { songIds = new[] { songId } })).Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(1, result.GetProperty("moved").GetInt32());
        Assert.False(File.Exists(Path.Combine(app.LibraryRoot, "A/B/1.m4a")));
        // Gone from the library: unknown now.
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsJsonAsync("/api/v1/library/trash", new { songIds = new[] { songId } })).StatusCode);
    }
}
