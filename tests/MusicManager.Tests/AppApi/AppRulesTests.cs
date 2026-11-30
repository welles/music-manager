using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The rules in the app.</summary>
public class AppRulesTests
{
    private static HttpClient Client(SubsonicTestHost app)
    {
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        return client;
    }

    [Fact]
    public async Task ArtistRulesAreAddedChangedAndDeletedAndTheTestUsesThem()
    {
        using var app = new SubsonicTestHost();
        var client = Client(app);
        // Without a rule the band is split at "&".
        var before = await (await client.PostAsJsonAsync("/api/v1/rules/test", new { artist = "Simon & Garfunkel", title = "Song" })).Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(2, before.GetProperty("artists").GetArrayLength());

        var created = await (await client.PostAsJsonAsync("/api/v1/rules/artist", new { kind = "noSplit", pattern = " Simon & Garfunkel " })).Content.ReadFromJsonAsync<JsonElement>();
        var id = created.GetProperty("id").GetInt32();
        Assert.Equal("Simon & Garfunkel", created.GetProperty("pattern").GetString());
        var after = await (await client.PostAsJsonAsync("/api/v1/rules/test", new { artist = "Simon & Garfunkel", title = "Song" })).Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(["Simon & Garfunkel"], after.GetProperty("artists").EnumerateArray().Select(a => a.GetString()));
        Assert.Contains("Simon & Garfunkel", after.GetProperty("path").GetString());

        var changed = await client.PostAsJsonAsync("/api/v1/rules/artist", new { id, kind = "forceReplace", pattern = "Simon & Garfunkel", replacement = "S&G" });
        Assert.Equal("forceReplace", (await changed.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("kind").GetString());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/rules/artist", new { kind = "nope", pattern = "X" })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/rules/artist", new { kind = "noSplit", pattern = " " })).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsJsonAsync("/api/v1/rules/artist", new { id = 999, kind = "noSplit", pattern = "X" })).StatusCode);

        var rules = await client.GetFromJsonAsync<JsonElement>("/api/v1/rules");
        // Next to the seeded rules.
        Assert.Contains(rules.GetProperty("artistRules").EnumerateArray(), r => r.GetProperty("id").GetInt32() == id && r.GetProperty("replacement").GetString() == "S&G");
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/rules/artist/{id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.DeleteAsync($"/api/v1/rules/artist/{id}")).StatusCode);
    }

    [Fact]
    public async Task SeparatorsAndSourcesAreSaved()
    {
        using var app = new SubsonicTestHost();
        var client = Client(app);
        var saved = await client.PutAsJsonAsync("/api/v1/rules/splitters", new { splitters = new[] { " x ", " x ", "", " vs. " } });
        Assert.Equal([" x ", " vs. "], (await saved.Content.ReadFromJsonAsync<JsonElement>()).EnumerateArray().Select(s => s.GetString()));
        Assert.Equal([" x ", " vs. "], (await client.GetFromJsonAsync<JsonElement>("/api/v1/rules")).GetProperty("splitters").EnumerateArray().Select(s => s.GetString()));
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PutAsJsonAsync("/api/v1/rules/splitters", new { })).StatusCode);

        var source = await (await client.PostAsJsonAsync("/api/v1/rules/sources", new
        {
            name = "Deemix", folderName = "deemix", enabled = true, trimTrackTotal = true, deleteTags = new[] { " show", "discnumber", "" },
        })).Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(["show", "discnumber"], source.GetProperty("deleteTags").EnumerateArray().Select(t => t.GetString()));
        Assert.True(source.GetProperty("trimTrackTotal").GetBoolean());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/rules/sources", new { name = "X", folderName = "" })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/rules/sources/{source.GetProperty("id").GetInt32()}")).StatusCode);
    }
}
