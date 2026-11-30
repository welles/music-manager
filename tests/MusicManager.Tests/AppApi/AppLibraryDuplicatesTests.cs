using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>Duplicates within the library, checked from the app.</summary>
public class AppLibraryDuplicatesTests
{
    private static async Task<JsonElement> ScanAsync(HttpClient client)
    {
        var before = (await client.GetFromJsonAsync<JsonElement>("/api/v1/library/duplicates")).TryGetProperty("finished", out var f) ? f.GetString() : null;
        Assert.Equal(HttpStatusCode.Accepted, (await client.PostAsync("/api/v1/library/duplicates/scan", null)).StatusCode);
        var state = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/duplicates");
        // Until this check has finished: a new time, not the one of a check before.
        string? Finished(JsonElement s) => s.TryGetProperty("finished", out var v) ? v.GetString() : null;
        for (var i = 0; i < 200 && (state.GetProperty("running").GetBoolean() || Finished(state) == null || Finished(state) == before); i++)
        {
            await Task.Delay(50);
            state = await client.GetFromJsonAsync<JsonElement>("/api/v1/library/duplicates");
        }

        Assert.False(state.GetProperty("running").GetBoolean());
        return state;
    }

    [Fact]
    public async Task AGroupIsFoundAndOneFileKeptOrTheGroupDismissed()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("A/One/A - S.m4a", new TagSet { Title = "S", Artist = "A", AlbumArtist = "A", Album = "One" });
        app.AddFile("A/Two/A - S.m4a", new TagSet { Title = "S", Artist = "A", AlbumArtist = "A", Album = "Two" });
        app.AddFile("B/One/B - T.m4a", new TagSet { Title = "T", Artist = "B", AlbumArtist = "B", Album = "One" });
        app.AddFile("B/Two/B - T.m4a", new TagSet { Title = "T", Artist = "B", AlbumArtist = "B", Album = "Two" });
        await app.ScanAsync();
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        var groups = (await ScanAsync(client)).GetProperty("groups").EnumerateArray().ToList();
        Assert.Equal(2, groups.Count);
        var a = groups.First(g => g.GetProperty("entries")[0].GetProperty("artist").GetString() == "A");
        var b = groups.First(g => g.GetProperty("entries")[0].GetProperty("artist").GetString() == "B");

        // Keep one file of A: the other goes to the trash.
        var keep = a.GetProperty("entries")[0];
        var other = a.GetProperty("entries")[1].GetProperty("relativePath").GetString()!;
        Assert.Equal(HttpStatusCode.BadRequest,
            (await client.PostAsJsonAsync("/api/v1/library/duplicates/keep", new { key = a.GetProperty("key").GetString(), entryId = 99999 })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,
            (await client.PostAsJsonAsync("/api/v1/library/duplicates/keep", new { key = a.GetProperty("key").GetString(), entryId = keep.GetProperty("entryId").GetInt32() })).StatusCode);
        Assert.False(File.Exists(Path.Combine(app.LibraryRoot, other)));
        Assert.True(File.Exists(Path.Combine(app.LibraryRoot, keep.GetProperty("relativePath").GetString()!)));
        // Decided: the group is gone.
        Assert.Equal(HttpStatusCode.Conflict,
            (await client.PostAsJsonAsync("/api/v1/library/duplicates/dismiss", new { key = a.GetProperty("key").GetString() })).StatusCode);

        // B is no duplicate: it does not come back with the next check.
        Assert.Equal(HttpStatusCode.NoContent,
            (await client.PostAsJsonAsync("/api/v1/library/duplicates/dismiss", new { key = b.GetProperty("key").GetString() })).StatusCode);
        Assert.Empty((await ScanAsync(client)).GetProperty("groups").EnumerateArray());
    }
}
