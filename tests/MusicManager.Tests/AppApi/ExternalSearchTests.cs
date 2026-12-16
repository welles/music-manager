using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Services;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>
/// The free search in Spotify/Deezer of the file page: hits are rated against the file, and an added hit is loaded again
/// with all its data and joins the file's matches. Deezer is faked (no network).
/// </summary>
public sealed class ExternalSearchTests : IDisposable
{
    private readonly SubsonicTestHost _base = new();
    private readonly Microsoft.AspNetCore.Mvc.Testing.WebApplicationFactory<Program> _host;
    private readonly HttpClient _client;

    public ExternalSearchTests()
    {
        _host = _base.WithWebHostBuilder(b => b.ConfigureTestServices(services =>
            services.AddHttpClient<DeezerClient>().ConfigurePrimaryHttpMessageHandler(() => new FakeDeezer())));
        _client = _host.CreateClient();
        _client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
    }

    public void Dispose()
    {
        _client.Dispose();
        _host.Dispose();
        _base.Dispose();
    }

    private sealed class FakeDeezer : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            var path = request.RequestUri!.AbsolutePath;
            var json = path switch
            {
                "/search" => """
                    {"data":[
                      {"id":2,"title":"Something Else","artist":{"name":"Nobody"},"album":{"title":"B"},"duration":90},
                      {"id":1,"title":"Song A","artist":{"name":"Band X"},"album":{"title":"Album","cover_xl":"https://covers.test/a.jpg"},
                       "duration":200,"link":"https://www.deezer.com/track/1"}
                    ]}
                    """,
                "/track/1" => """
                    {"id":1,"title":"Song A","link":"https://www.deezer.com/track/1","artist":{"name":"Band X"},
                     "album":{"id":10,"title":"Album","cover_xl":"https://covers.test/a.jpg"},
                     "contributors":[{"name":"Band X","role":"Main"},{"name":"Guest","role":"Featured"}],
                     "track_position":3,"disk_number":1,"duration":200,"isrc":"DE0000000001"}
                    """,
                "/track/2" => """
                    {"id":2,"title":"Something Else","artist":{"name":"Nobody"},"album":{"id":10,"title":"Album"},"duration":90}
                    """,
                // The quota: Deezer answers it with 200 and an error object, too.
                "/track/429" => """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""",
                // The track loads, its album hits the quota.
                "/track/3" => """{"id":3,"title":"Song C","artist":{"name":"Band X"},"album":{"id":11,"title":"Other"}}""",
                "/album/11" => """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""",
                "/album/10" => """
                    {"artist":{"name":"Band X"},"record_type":"single","release_date":"2021-05-07","nb_tracks":5,"label":"Label",
                     "genres":{"data":[{"name":"Pop"}]}}
                    """,
                _ => """{"error":{"type":"DataException","message":"no data","code":800}}""",
            };
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(json, Encoding.UTF8, "application/json") });
        }
    }

    private async Task<int> SeedAsync(FileStatus status)
    {
        await using var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var file = new TrackFile
        {
            RelativePath = "dl/a.m4a", Group = new InboxGroup { RelativeFolder = "dl" }, Status = status, DurationSeconds = 200,
            CleanedTags = new TagSet { Title = "Song A", Artist = "Band X", Artists = ["Band X"] },
            ExternalMatches = [new ExternalMatch { Source = "spotify", Id = "s1", Title = "Song A", Artists = ["Band X"], Score = 0.9 }],
        };
        db.Files.Add(file);
        await db.SaveChangesAsync();
        return file.Id;
    }

    [Fact]
    public async Task HitsAreRatedAgainstTheFileBestFirst()
    {
        var id = await SeedAsync(FileStatus.NotInMusicBrainz);
        var hits = await _client.GetFromJsonAsync<JsonElement>($"/api/v1/files/{id}/external/search?source=deezer&q=band%20x%20song");
        Assert.Equal(2, hits.GetArrayLength());
        Assert.Equal("deezer:1", hits[0].GetProperty("key").GetString());
        Assert.Equal(1.0, hits[0].GetProperty("score").GetDouble());
        Assert.True(hits[1].GetProperty("score").GetDouble() < 0.5);

        // A Deezer link loads just that track.
        var linked = await _client.GetFromJsonAsync<JsonElement>(
            $"/api/v1/files/{id}/external/search?source=deezer&q={Uri.EscapeDataString("https://www.deezer.com/de/track/1")}");
        Assert.Equal("deezer:1", Assert.Single(linked.EnumerateArray()).GetProperty("key").GetString());
        // Also when Spotify is chosen (and not even set up): the link says where the track is.
        var other = await _client.GetFromJsonAsync<JsonElement>(
            $"/api/v1/files/{id}/external/search?source=spotify&q={Uri.EscapeDataString("https://www.deezer.com/track/1")}");
        Assert.Equal("deezer:1", Assert.Single(other.EnumerateArray()).GetProperty("key").GetString());
        var detail = await _client.GetFromJsonAsync<JsonElement>($"/api/v1/files/{id}");
        Assert.False(detail.GetProperty("spotifyConfigured").GetBoolean());

        Assert.Equal(HttpStatusCode.BadRequest, (await _client.GetAsync($"/api/v1/files/{id}/external/search?source=tidal&q=x")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await _client.GetAsync("/api/v1/files/999/external/search?source=deezer&q=x")).StatusCode);
        // Spotify without client ID and secret: a clear message instead of an empty list.
        var spotify = await _client.GetAsync($"/api/v1/files/{id}/external/search?source=spotify&q=x");
        Assert.Equal(HttpStatusCode.Conflict, spotify.StatusCode);
        Assert.Contains("nicht eingerichtet", await spotify.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task AnAddedHitJoinsTheMatchesWithAllItsData()
    {
        var id = await SeedAsync(FileStatus.Done);
        var added = await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "1" });
        Assert.Equal(HttpStatusCode.OK, added.StatusCode);
        Assert.Equal("deezer:1", (await added.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("key").GetString());
        // Added twice: still once.
        Assert.Equal(HttpStatusCode.OK, (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "1" })).StatusCode);

        await using var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var file = await db.Files.AsNoTracking().Include(f => f.Events).FirstAsync(f => f.Id == id);
        Assert.Equal(["spotify:s1", "deezer:1"], file.ExternalMatches.Select(m => m.Key));
        var match = file.ExternalMatches[1];
        Assert.Equal(["Guest"], match.FeaturedArtists);
        Assert.Equal(3, match.TrackNumber);
        Assert.Equal("Label", match.Label);
        Assert.Equal(1.0, match.Score);
        Assert.False(match.FromTagLink);
        Assert.Contains(file.Events, e => e.Message.StartsWith("Aus der Suche in Deezer hinzugefügt"));

        // Unknown at Deezer, or a source that does not exist.
        Assert.Equal(HttpStatusCode.Conflict, (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "404" })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "tidal", id = "1" })).StatusCode);
        foreach (var (source, bad) in new[] { ("deezer", "01"), ("deezer", "abc"), ("spotify", "abc") })
            Assert.Equal(HttpStatusCode.BadRequest, (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source, id = bad })).StatusCode);
        // Deezer's quota is not "unknown track": the server says it is not possible right now.
        Assert.Equal(HttpStatusCode.BadGateway, (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "429" })).StatusCode);
        // Also on the album: nothing incomplete is saved.
        Assert.Equal(HttpStatusCode.BadGateway, (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "3" })).StatusCode);
        await using (var after = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
            Assert.DoesNotContain((await after.Files.AsNoTracking().FirstAsync(f => f.Id == id)).ExternalMatches, m => m.Key == "deezer:3");
        // Spotify without client ID and secret: said as it is, not "unknown track".
        var spotify = await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "spotify", id = "4uLU6hMCjMI75M1A2tKUQC" });
        Assert.Equal(HttpStatusCode.Conflict, spotify.StatusCode);
        Assert.Contains("nicht eingerichtet", await spotify.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task TwoAddsAtOnceBothStay()
    {
        var id = await SeedAsync(FileStatus.NotInMusicBrainz);
        var responses = await Task.WhenAll(
            _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "1" }),
            _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "2" }));
        Assert.All(responses, r => Assert.Equal(HttpStatusCode.OK, r.StatusCode));
        await using var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var keys = (await db.Files.AsNoTracking().FirstAsync(f => f.Id == id)).ExternalMatches.Select(m => m.Key).ToHashSet();
        Assert.Equal(new HashSet<string> { "spotify:s1", "deezer:1", "deezer:2" }, keys);
    }

    [Fact]
    public async Task AKnownMatchStaysAsItIs()
    {
        var id = await SeedAsync(FileStatus.NotInMusicBrainz);
        await using (var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var file = await db.Files.FirstAsync(f => f.Id == id);
            file.ExternalMatches = [new ExternalMatch { Source = "deezer", Id = "1", Title = "Song A", Score = 1, FromTagLink = true }];
            await db.SaveChangesAsync();
        }

        var added = await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "1" });
        Assert.Equal(HttpStatusCode.OK, added.StatusCode);
        Assert.True((await added.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("fromTagLink").GetBoolean());
        await using var check = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var match = Assert.Single((await check.Files.AsNoTracking().FirstAsync(f => f.Id == id)).ExternalMatches);
        Assert.True(match.FromTagLink);
    }

    [Fact]
    public async Task NothingIsAddedWhileThePipelineWorksOnTheFile()
    {
        var id = await SeedAsync(FileStatus.Processing);
        var response = await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "deezer", id = "1" });
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        await using var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        Assert.Single((await db.Files.AsNoTracking().FirstAsync(f => f.Id == id)).ExternalMatches);
    }
}

/// <summary>The same with Spotify set up (client ID and secret) and faked: search, a pasted link and adding a hit.</summary>
public sealed class SpotifySearchTests : IDisposable
{
    private const string TrackId = "4uLU6hMCjMI75M1A2tKUQC";

    private readonly SubsonicTestHost _base = new();
    private readonly Microsoft.AspNetCore.Mvc.Testing.WebApplicationFactory<Program> _host;
    private readonly HttpClient _client;

    public SpotifySearchTests()
    {
        _host = _base.WithWebHostBuilder(b =>
        {
            b.UseSetting("MusicManager:SpotifyClientId", "id");
            b.UseSetting("MusicManager:SpotifyClientSecret", "secret");
            b.ConfigureTestServices(services =>
                services.AddHttpClient<SpotifyClient>().ConfigurePrimaryHttpMessageHandler(() => new FakeSpotify()));
        });
        _client = _host.CreateClient();
        _client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
    }

    public void Dispose()
    {
        _client.Dispose();
        _host.Dispose();
        _base.Dispose();
    }

    private const string Track = $$$"""
        {"id":"{{{TrackId}}}","name":"Song A","artists":[{"name":"Band X"},{"name":"Guest"}],
         "album":{"name":"Album","artists":[{"name":"Band X"}],"album_type":"single","release_date":"2021-05-07","total_tracks":5,
                  "images":[{"url":"https://covers.test/s.jpg"}]},
         "track_number":3,"disc_number":1,"duration_ms":200000,"external_ids":{"isrc":"DE0000000001"},
         "external_urls":{"spotify":"https://open.spotify.com/track/{{{TrackId}}}"}}
        """;

    private sealed class FakeSpotify : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            var uri = request.RequestUri!;
            var (status, json) = uri.Host == "accounts.spotify.com"
                ? (HttpStatusCode.OK, """{"access_token":"token","expires_in":3600}""")
                : request.Headers.Authorization?.Parameter != "token" ? (HttpStatusCode.Unauthorized, "{}")
                : uri.AbsolutePath switch
                {
                    "/v1/search" => (HttpStatusCode.OK, $$$"""{"tracks":{"items":[{{{Track}}}]}}"""),
                    $"/v1/tracks/{TrackId}" => (HttpStatusCode.OK, Track),
                    _ => (HttpStatusCode.NotFound, """{"error":{"status":404}}"""),
                };
            return Task.FromResult(new HttpResponseMessage(status) { Content = new StringContent(json, Encoding.UTF8, "application/json") });
        }
    }

    private async Task<int> SeedAsync()
    {
        await using var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var file = new TrackFile
        {
            RelativePath = "dl/a.m4a", Group = new InboxGroup { RelativeFolder = "dl" }, Status = FileStatus.NotInMusicBrainz, DurationSeconds = 200,
            CleanedTags = new TagSet { Title = "Song A", Artist = "Band X", Artists = ["Band X"] },
        };
        db.Files.Add(file);
        await db.SaveChangesAsync();
        return file.Id;
    }

    [Fact]
    public async Task SearchLinkAndAddWork()
    {
        var id = await SeedAsync();
        Assert.True((await _client.GetFromJsonAsync<JsonElement>($"/api/v1/files/{id}")).GetProperty("spotifyConfigured").GetBoolean());

        var hits = await _client.GetFromJsonAsync<JsonElement>($"/api/v1/files/{id}/external/search?source=spotify&q=band%20x%20song%20a");
        var hit = Assert.Single(hits.EnumerateArray());
        Assert.Equal($"spotify:{TrackId}", hit.GetProperty("key").GetString());
        Assert.Equal(1.0, hit.GetProperty("score").GetDouble());

        // A Spotify link, even with Deezer chosen.
        var linked = await _client.GetFromJsonAsync<JsonElement>(
            $"/api/v1/files/{id}/external/search?source=deezer&q={Uri.EscapeDataString($"https://open.spotify.com/intl-de/track/{TrackId}?si=x")}");
        Assert.Equal($"spotify:{TrackId}", Assert.Single(linked.EnumerateArray()).GetProperty("key").GetString());

        var added = await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "spotify", id = TrackId });
        Assert.Equal(HttpStatusCode.OK, added.StatusCode);
        await using var db = await _host.Services.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        var match = Assert.Single((await db.Files.AsNoTracking().FirstAsync(f => f.Id == id)).ExternalMatches);
        Assert.Equal(["Band X", "Guest"], match.Artists);
        Assert.Equal(3, match.TrackNumber);
        Assert.Equal("DE0000000001", match.Isrc);

        // Unknown at Spotify.
        Assert.Equal(HttpStatusCode.Conflict,
            (await _client.PostAsJsonAsync($"/api/v1/files/{id}/external", new { source = "spotify", id = "0000000000000000000000" })).StatusCode);
    }
}
