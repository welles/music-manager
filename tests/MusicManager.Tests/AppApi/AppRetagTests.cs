using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Core.Model;
using MusicManager.Core.Services;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>Editing and retagging library files in the app.</summary>
public class AppRetagTests
{
    private static async Task<JsonElement> WaitAsync(HttpClient client)
    {
        for (var i = 0; i < 200; i++)
        {
            var state = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/retag");
            if (!state.GetProperty("running").GetBoolean()) return state;
            await Task.Delay(50);
        }

        throw new TimeoutException("The retag job did not end");
    }

    [Fact]
    public async Task AnEditIsPreviewedAndWrittenToTheFile()
    {
        using var app = new SubsonicTestHost();
        var path = app.AddFile("X/Album/01 One.m4a", new TagSet
        {
            Title = "One", Artist = "X", Artists = ["X"], Album = "Album", AlbumArtist = "X", AlbumArtists = ["X"], TrackNumber = 1, Date = "2020",
        });
        await app.ScanAsync();
        var entry = (await app.EntryAsync("X/Album/01 One.m4a"))!;
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        var form = await client.GetFromJsonAsync<JsonElement>($"/api/v1/library/edit?songIds={entry.SongId}");
        var row = Assert.Single(form.GetProperty("rows").EnumerateArray());
        Assert.Equal("One", row.GetProperty("title").GetString());
        Assert.Equal("X", row.GetProperty("artists").GetString());
        Assert.Equal("Album", form.GetProperty("album").GetString());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/library/edit?songIds=tr-nope")).StatusCode);

        var started = await client.PostAsJsonAsync("/api/v1/library/edit", new
        {
            rows = new[] { new { entryId = entry.Id, track = 1, title = "One (Live)", artists = "X" } }, album = "Album",
        });
        Assert.Equal(HttpStatusCode.Accepted, started.StatusCode);
        var preview = Assert.Single((await WaitAsync(client)).GetProperty("previews").EnumerateArray());
        Assert.True(preview.GetProperty("changed").GetBoolean());
        Assert.Contains(preview.GetProperty("after").EnumerateArray(), f => f.GetProperty("values").EnumerateArray().Any(v => v.GetString() == "One (Live)"));
        // Nothing is written yet.
        Assert.Equal("One", TagIo.Read(path).Title);

        var generation = (await client.GetFromJsonAsync<JsonElement>("/api/v1/library/retag")).GetProperty("generation").GetInt32();
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/library/retag/apply", new { entryIds = new[] { 999 }, generation })).StatusCode);
        // A preview the app did not see is not written.
        Assert.Equal(HttpStatusCode.Conflict,
            (await client.PostAsJsonAsync("/api/v1/library/retag/apply", new { entryIds = new[] { entry.Id }, generation = generation - 1 })).StatusCode);
        var applied = await client.PostAsJsonAsync("/api/v1/library/retag/apply", new { entryIds = new[] { entry.Id }, movePaths = false, generation });
        Assert.Equal(HttpStatusCode.Accepted, applied.StatusCode);
        var done = Assert.Single((await WaitAsync(client)).GetProperty("previews").EnumerateArray());
        Assert.True(done.GetProperty("applied").GetBoolean());
        Assert.Equal("One (Live)", TagIo.Read(path).Title);
    }
}
