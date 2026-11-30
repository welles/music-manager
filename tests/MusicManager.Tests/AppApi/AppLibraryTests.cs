using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The library's problem list in the app.</summary>
public class AppLibraryTests
{
    [Fact]
    public async Task TracksAreFilteredByProblemAndSearchAndEditableByEntry()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("X/Album/01 One.m4a", new TagSet { Title = "One", Artist = "X", Artists = ["X"], Album = "Album", AlbumArtist = "X", Genres = ["Rock"] });
        app.AddFile("Y/Other/01 Two.m4a", new TagSet { Title = "Two", Artist = "Y", Artists = ["Y"], Album = "Other", AlbumArtist = "Y" });
        await app.ScanAsync();
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        var all = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/tracks");
        Assert.Equal(2, all.GetProperty("total").GetInt32());
        var counts = all.GetProperty("problems").EnumerateArray().ToDictionary(p => p.GetProperty("problem").GetString()!, p => p.GetProperty("count").GetInt32());
        Assert.Equal(1, counts["noGenre"]);

        var noGenre = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/tracks?problem=noGenre");
        var track = Assert.Single(noGenre.GetProperty("tracks").EnumerateArray());
        Assert.Equal("Two", track.GetProperty("title").GetString());
        Assert.Contains("noGenre", track.GetProperty("problems").EnumerateArray().Select(p => p.GetString()));
        Assert.Single((await client.GetFromJsonAsync<JsonElement>("/api/v1/library/tracks?q=other")).GetProperty("tracks").EnumerateArray());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/library/tracks?problem=nope")).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/library/tracks?problem=oldRules,editedOutside")).StatusCode);

        // All files of a problem retag on the server, without the list's cap.
        var started = await client.PostAsJsonAsync("/api/v1/library/retag", new { problem = "noGenre", discardOutsideEdits = false });
        Assert.Equal(HttpStatusCode.Accepted, started.StatusCode);
        var job = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/retag");
        for (var i = 0; i < 200 && job.GetProperty("running").GetBoolean(); i++)
        {
            await Task.Delay(50);
            job = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/retag");
        }

        Assert.False(job.GetProperty("running").GetBoolean());
        Assert.Equal(track.GetProperty("entryId").GetInt32(), Assert.Single(job.GetProperty("previews").EnumerateArray()).GetProperty("entryId").GetInt32());

        // The edit form also by the file's entry (for files without a song ID).
        var form = await client.GetFromJsonAsync<JsonElement>($"/api/v1/library/edit?entryIds={track.GetProperty("entryId").GetInt32()}");
        Assert.Equal("Two", Assert.Single(form.GetProperty("rows").EnumerateArray()).GetProperty("title").GetString());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.GetAsync("/api/v1/library/edit?entryIds=x")).StatusCode);
    }
}
