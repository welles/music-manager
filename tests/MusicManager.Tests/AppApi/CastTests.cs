using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Core.Catalog;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;
using MusicManager.Web.AppApi;
using Microsoft.AspNetCore.Hosting;

namespace MusicManager.Tests.AppApi;

/// <summary>Signed stream and cover URLs for Cast devices under /cast.</summary>
public class CastTests
{
    private static string Url(string kind, string path, string id, long exp, string key = SubsonicTestHost.AppKey, string query = "") =>
        $"{path}?{query}exp={exp}&sig={CastLinks.Sign(key, kind, id, exp)}";

    private static long In(TimeSpan span) => DateTimeOffset.UtcNow.Add(span).ToUnixTimeSeconds();

    [Fact]
    public async Task StreamsWithASignedUrlAndNoKey()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("A/B/1.m4a", new TagSet { Title = "One", Artist = "A", Artists = ["A"], Album = "B", AlbumArtist = "A", AlbumArtists = ["A"] });
        await app.ScanAsync();
        var songId = (await app.EntryAsync("A/B/1.m4a"))!.SongId!;
        // No app key, no Access token: the speaker has only the URL.
        var client = app.CreateClient();
        var path = $"/cast/songs/{songId}/stream";
        var exp = In(TimeSpan.FromDays(2));

        var response = await client.GetAsync(Url(CastLinks.Song, path, songId, exp));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("audio/mp4", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal("*", response.Headers.GetValues("Access-Control-Allow-Origin").Single());
        Assert.Equal(new FileInfo(Path.Combine(app.LibraryRoot, "A/B/1.m4a")).Length, (await response.Content.ReadAsByteArrayAsync()).Length);

        var range = new HttpRequestMessage(HttpMethod.Get, Url(CastLinks.Song, path, songId, exp));
        range.Headers.Range = new RangeHeaderValue(0, 9);
        Assert.Equal(HttpStatusCode.PartialContent, (await client.SendAsync(range)).StatusCode);

        // Unsigned, expired, signed for too long, with another key, for another song or as a cover: refused.
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(path)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(Url(CastLinks.Song, path, songId, In(TimeSpan.FromMinutes(-1))))).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(Url(CastLinks.Song, path, songId, In(TimeSpan.FromDays(30))))).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(Url(CastLinks.Song, path, songId, exp, key: "other"))).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(Url(CastLinks.Song, path, "tr-other", exp))).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(Url(CastLinks.Cover, path, songId, exp))).StatusCode);
        // Signed, but not in the library.
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync(Url(CastLinks.Song, "/cast/songs/tr-gone/stream", "tr-gone", exp))).StatusCode);
    }

    [Fact]
    public async Task ServesSignedCovers()
    {
        using var app = new SubsonicTestHost();
        var client = app.CreateClient();
        var id = SmartPlaylists.All.Id;
        var exp = In(TimeSpan.FromDays(1));

        var cover = await client.GetAsync(Url(CastLinks.Cover, $"/cast/covers/{id}", id, exp, query: "size=600&"));
        Assert.Equal(HttpStatusCode.OK, cover.StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync($"/cast/covers/{id}")).StatusCode);
    }

    /// <summary>The app signs the same way (CastLinksTest.kt checks the same value).</summary>
    [Fact]
    public void SignatureIsStable() =>
        Assert.Equal("cMFvsvV6hR_TYqpqdcP2BNVCeUauqd9NcVeuoVZhMAo", CastLinks.Sign("test-app-key", CastLinks.Song, "tr-1", 1_800_000_000));

    [Fact]
    public async Task InfoNamesTheCastAddress()
    {
        using var app = new SubsonicTestHost();
        using var withCastUrl = app.WithWebHostBuilder(b => b.UseSetting("MusicManager:CastUrl", "http://192.168.1.10:8080/"));
        var client = withCastUrl.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        var info = await client.GetFromJsonAsync<JsonElement>("/api/v1/info");
        Assert.Equal("http://192.168.1.10:8080", info.GetProperty("castUrl").GetString());
    }
}
