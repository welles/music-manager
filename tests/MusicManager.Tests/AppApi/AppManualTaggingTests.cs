using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>Manual tagging in the app.</summary>
public class AppManualTaggingTests
{
    private static async Task<(SubsonicTestHost App, HttpClient Client, int A, int B, int Done)> StartAsync()
    {
        var app = new SubsonicTestHost();
        int a, b, done;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var group = new InboxGroup { RelativeFolder = "dl", Open = false };
            var first = new TrackFile
            {
                RelativePath = "dl/01 a.m4a", Group = group, Status = FileStatus.NotInMusicBrainz,
                CleanedTags = new TagSet { Title = "a", Artist = "x", Album = "Demo", Genres = ["Rock", "Pop"] },
                ExternalMatches = [new ExternalMatch { Source = "deezer", Id = "1", Title = "A", Artists = ["X"], Album = "Demo Tape", TrackNumber = 1, ReleaseDate = "2021", Score = 0.9 }],
            };
            var second = new TrackFile
            {
                RelativePath = "dl/02 b.m4a", Group = group, Status = FileStatus.NeedsReview,
                CleanedTags = new TagSet { Title = "b", Artist = "x", Album = "Demo", TrackNumber = 2 },
                AiSuggestion = new AiTagSuggestion { Artist = "X", Title = "B", Album = "Demo Tape", Confidence = 0.6 },
            };
            var filed = new TrackFile { RelativePath = "dl/03 c.m4a", Group = group, Status = FileStatus.Done };
            db.Files.AddRange(first, second, filed);
            await db.SaveChangesAsync();
            (a, b, done) = (first.Id, second.Id, filed.Id);
        }

        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        return (app, client, a, b, done);
    }

    [Fact]
    public async Task TheFormIsPrefilledFromTheMatchTheAiAndTheTags()
    {
        var (app, client, a, b, done) = await StartAsync();
        using var _ = app;
        var form = await client.GetFromJsonAsync<JsonElement>($"/api/v1/review/manual?ids={a},{b},{done}");
        // The filed file is left out.
        var rows = form.GetProperty("rows").EnumerateArray().ToList();
        Assert.Equal([a, b], rows.Select(r => r.GetProperty("id").GetInt32()));
        Assert.Equal("A", rows[0].GetProperty("title").GetString());
        Assert.Equal(1, rows[0].GetProperty("track").GetInt32());
        Assert.Equal("B", rows[1].GetProperty("title").GetString());
        Assert.Equal(2, rows[1].GetProperty("track").GetInt32());
        Assert.Equal("Demo Tape", form.GetProperty("album").GetString());
        Assert.Equal("2021", form.GetProperty("date").GetString());
        Assert.Equal("Rock, Pop", form.GetProperty("genres").GetString());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/review/manual?ids=1,x")).StatusCode);
    }

    [Fact]
    public async Task TheFilesAreTaggedOnceAndBadFormsRefused()
    {
        var (app, client, a, b, done) = await StartAsync();
        using var _ = app;
        object Form(params object[] rows) => new { rows, album = "Demo Tape", albumArtist = "", date = "2021", genres = "Rock" };

        var preview = await client.PostAsJsonAsync("/api/v1/review/manual/preview", Form(new { id = a, track = 1, artist = "X", title = "A" }));
        var path = Assert.Single((await preview.Content.ReadFromJsonAsync<JsonElement>()).EnumerateArray()).GetString();
        Assert.Contains("Demo Tape", path);

        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/review/manual", Form(new { id = a, artist = "X", title = " " }))).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/review/manual", new { rows = new[] { new { id = a, artist = "X", title = "A" } }, cover = "%%" })).StatusCode);
        // A filed file cannot be tagged by hand.
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/api/v1/review/manual", Form(new { id = done, artist = "X", title = "C" }))).StatusCode);

        var ok = await client.PostAsJsonAsync("/api/v1/review/manual", Form(new { id = a, track = 1, artist = "X", title = "A" }, new { id = b, track = 2, artist = "X", title = "B" }));
        Assert.Equal(HttpStatusCode.NoContent, ok.StatusCode);
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var files = await db.Files.AsNoTracking().Where(f => f.Id == a || f.Id == b).OrderBy(f => f.Id).ToListAsync();
            Assert.All(files, f => Assert.True(f.ManuallyTagged));
            Assert.Equal(["A", "B"], files.Select(f => f.FinalTags!.Title));
            Assert.Equal(2, files[0].FinalTags!.TrackCount);
        }

        // Done once: a second time is refused.
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/api/v1/review/manual", Form(new { id = a, artist = "X", title = "A" }))).StatusCode);
    }
}
