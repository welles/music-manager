using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The maintenance actions in the app.</summary>
public class AppMaintenanceTests
{
    [Fact]
    public async Task TheStatesAreListedAndAJobStartsOnce()
    {
        using var app = new SubsonicTestHost();
        app.AddFile("X/Album/01 One.m4a", new TagSet { Title = "One", Artist = "X", AlbumArtist = "X", Album = "Album" });
        await app.ScanAsync();
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        var state = await client.GetFromJsonAsync<JsonElement>("/api/v1/maintenance");
        Assert.False(state.GetProperty("covers").GetProperty("running").GetBoolean());
        Assert.False(state.GetProperty("squares").GetProperty("running").GetBoolean());
        Assert.Equal(1, state.GetProperty("replayGainMissing").GetInt32());

        Assert.Equal(HttpStatusCode.Accepted, (await client.PostAsync("/api/v1/maintenance/replaygain", null)).StatusCode);
        for (var i = 0; i < 200 && (await client.GetFromJsonAsync<JsonElement>("/api/v1/maintenance")).GetProperty("replayGain").GetProperty("running").GetBoolean(); i++)
            await Task.Delay(50);
        var done = await client.GetFromJsonAsync<JsonElement>("/api/v1/maintenance");
        Assert.False(done.GetProperty("replayGain").GetProperty("running").GetBoolean());
        Assert.Equal(1, done.GetProperty("replayGain").GetProperty("total").GetInt32());
    }
}
