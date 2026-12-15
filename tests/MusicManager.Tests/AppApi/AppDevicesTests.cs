using System.Net;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.WebUtilities;
using MusicManager.Tests.Subsonic;
using MusicManager.Web.AppApi;

namespace MusicManager.Tests.AppApi;

/// <summary>The app's setup JSON / QR code in the web app's settings: only for the owner, never for a service token.</summary>
public class AppDevicesTests
{
    private static HttpClient Client(SubsonicTestHost app, bool devices = true, bool onlyIncomplete = false) =>
        app.WithWebHostBuilder(b =>
        {
            if (onlyIncomplete) b.UseSetting("MusicManager:Devices:tablet:ClientId", "id-tablet");
            if (!devices) return;
            b.UseSetting("MusicManager:Devices:phone:ClientId", "id-phone");
            b.UseSetting("MusicManager:Devices:phone:ClientSecret", "secret-phone");
            b.UseSetting("MusicManager:Devices:tablet:ClientId", "id-tablet");
        }).CreateClient();

    private static string Jwt(object payload) =>
        "e30." + WebEncoders.Base64UrlEncode(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(payload))) + ".sig";

    [Fact]
    public async Task TheOwnerGetsTheDevicesSetupJsonWithTheAppKey()
    {
        using var app = new SubsonicTestHost();
        var client = Client(app);
        var request = new HttpRequestMessage(HttpMethod.Get, "/devices/phone/setup.json");
        request.Headers.Add(AppDeviceEndpoints.AccessJwtHeader, Jwt(new { email = "owner@example.com" }));
        var response = await client.SendAsync(request);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("no-store", response.Headers.CacheControl?.ToString());
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal("http://localhost", json.RootElement.GetProperty("url").GetString());
        Assert.Equal(SubsonicTestHost.AppKey, json.RootElement.GetProperty("apiKey").GetString());
        Assert.Equal("id-phone", json.RootElement.GetProperty("clientId").GetString());
        Assert.Equal("secret-phone", json.RootElement.GetProperty("clientSecret").GetString());

        var qr = await client.GetAsync("/devices/PHONE/qr.svg");
        Assert.Equal(HttpStatusCode.OK, qr.StatusCode);
        Assert.Equal("image/svg+xml", qr.Content.Headers.ContentType?.MediaType);
        Assert.Contains("<svg", await qr.Content.ReadAsStringAsync());
    }

    [Theory]
    [InlineData("{\"common_name\":\"abc.access\"}")]
    [InlineData("{\"email\":\"\",\"common_name\":\"abc.access\"}")]
    [InlineData("not-a-jwt")]
    public async Task AServiceTokenGetsNothing(string payload)
    {
        using var app = new SubsonicTestHost();
        var client = Client(app);
        var request = new HttpRequestMessage(HttpMethod.Get, "/devices/phone/setup.json");
        var header = payload.StartsWith('{') ? "e30." + WebEncoders.Base64UrlEncode(Encoding.UTF8.GetBytes(payload)) + ".sig" : payload;
        request.Headers.Add(AppDeviceEndpoints.AccessJwtHeader, header);
        Assert.Equal(HttpStatusCode.NotFound, (await client.SendAsync(request)).StatusCode);
    }

    [Fact]
    public async Task UnknownOrIncompleteDevicesAreNotFound()
    {
        using var app = new SubsonicTestHost();
        var client = Client(app);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/devices/tablet/setup.json")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/devices/App/setup.json")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/devices/other/qr.svg")).StatusCode);
    }

    [Fact]
    public async Task WithoutDevicesThereIsOneEntryWithoutServiceToken()
    {
        using var app = new SubsonicTestHost();
        var client = Client(app, devices: false);
        var response = await client.GetAsync($"/devices/{AppDevices.Fallback}/setup.json");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal(SubsonicTestHost.AppKey, json.RootElement.GetProperty("apiKey").GetString());
        Assert.Equal("", json.RootElement.GetProperty("clientId").GetString());
    }

    [Fact]
    public async Task AnIncompleteDeviceDoesNotFallBackToTheEntryWithoutToken()
    {
        using var app = new SubsonicTestHost();
        var client = Client(app, devices: false, onlyIncomplete: true);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync($"/devices/{AppDevices.Fallback}/setup.json")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/devices/tablet/setup.json")).StatusCode);
    }
}
