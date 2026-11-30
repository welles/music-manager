using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Nodes;
using MusicManager.Core.Configuration;
using MusicManager.Core.Pipeline;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The settings in the app.</summary>
public class AppSettingsTests
{
    [Fact]
    public async Task TheSettingsRoundTripAndBadValuesAreRefused()
    {
        using var app = new SubsonicTestHost();
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        var settings = (await client.GetFromJsonAsync<JsonObject>("/api/v1/settings"))!;
        Assert.Equal("whenMessy", settings["aiCleanupMode"]!.GetValue<string>());
        Assert.NotNull(settings["weights"]!["match"]);

        settings["trashRetentionDays"] = 7;
        settings["aiCleanupMode"] = "always";
        settings["weights"]!["match"] = 42.5;
        var saved = await client.PutAsJsonAsync("/api/v1/settings", settings);
        Assert.Equal(HttpStatusCode.OK, saved.StatusCode);
        var stored = await app.Get<SettingsService>().GetAsync();
        Assert.Equal(7, stored.TrashRetentionDays);
        Assert.Equal(AiCleanupMode.Always, stored.AiCleanupMode);
        Assert.Equal(42.5, stored.Weights.Match);
        // Fields the app did not touch stay as they were.
        Assert.Equal(new AppSettings().AudioExtensions, stored.AudioExtensions);

        settings["aacBitrateKbps"] = 20;
        var refused = await client.PutAsJsonAsync("/api/v1/settings", settings);
        Assert.Equal(HttpStatusCode.BadRequest, refused.StatusCode);
        Assert.Contains("AAC-Bitrate", (await refused.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("error").GetString());
        settings["aacBitrateKbps"] = 256;
        settings["aiCleanupMode"] = "sometimes";
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PutAsJsonAsync("/api/v1/settings", settings)).StatusCode);

        var keys = await client.GetFromJsonAsync<JsonElement>("/api/v1/settings/keys");
        Assert.Equal(JsonValueKind.False, keys.GetProperty("anthropic").ValueKind);
    }
}
