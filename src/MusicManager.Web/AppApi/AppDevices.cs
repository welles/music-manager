using System.Text.Json;
using Microsoft.Extensions.Options;
using Microsoft.AspNetCore.WebUtilities;
using MusicManager.Core.Configuration;
using QRCoder;

namespace MusicManager.Web.AppApi;

/// <summary>
/// The devices running the Android app, each with its Cloudflare Access service token from
/// <c>MusicManager:Devices:&lt;name&gt;:ClientId/ClientSecret</c> (env <c>MusicManager__Devices__phone__ClientId</c> …).
/// The tokens are managed in Cloudflare; the server only hands them, with the app key, to the owner as the app's setup
/// JSON / QR code. Without configured devices but with an app key there is one entry "App" without a service token
/// (a server not behind Cloudflare Access).
/// </summary>
public sealed class AppDevices(IConfiguration config, IOptions<MusicManagerOptions> options, ILogger<AppDevices> log)
{
    public const string Fallback = "App";

    public sealed record Token(string ClientId, string ClientSecret);

    private string? AppKey => options.Value.AppApiKey is { Length: > 0 } key ? key : null;

    private IEnumerable<IConfigurationSection> Sections => config.GetSection("MusicManager:Devices").GetChildren();

    private static Token? TokenOf(IConfigurationSection section) =>
        section["ClientId"] is { Length: > 0 } id && section["ClientSecret"] is { Length: > 0 } secret ? new Token(id, secret) : null;

    private bool AnyDevice => Sections.Any();

    /// <summary>Incomplete devices already logged: the list is read on every render of the settings page.</summary>
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, bool> _warned = new(StringComparer.OrdinalIgnoreCase);

    private IReadOnlyList<(string Name, Token Token)> Configured
    {
        get
        {
            var devices = new List<(string, Token)>();
            foreach (var section in Sections)
            {
                if (TokenOf(section) is { } token) devices.Add((section.Key, token));
                else if (_warned.TryAdd(section.Key, true)) log.LogWarning("Device {Device} has no ClientId or ClientSecret (MusicManager__Devices__{Device}__…): left out", section.Key, section.Key);
            }
            return devices.OrderBy(d => d.Item1, StringComparer.OrdinalIgnoreCase).ToList();
        }
    }

    /// <summary>The devices to show; empty without an app key (the app could not connect anyway).</summary>
    public IReadOnlyList<string> Names => AppKey == null ? []
        : AnyDevice ? Configured.Select(d => d.Name).ToList()
        : [Fallback];

    /// <summary>The setup JSON of a device, or null when it does not exist.</summary>
    public string? SetupJson(string name, string url)
    {
        if (AppKey is not { } key) return null;
        if (!AnyDevice)
            return string.Equals(name, Fallback, StringComparison.OrdinalIgnoreCase) ? Serialize(url, key, null) : null;
        var devices = Configured;
        var match = devices.FirstOrDefault(d => string.Equals(d.Name, name, StringComparison.OrdinalIgnoreCase));
        return match.Token is { } token ? Serialize(url, key, token) : null;
    }

    /// <summary>What the app reads from the QR code or the clipboard (ServerConfig.parseSetupJson).</summary>
    internal static string Serialize(string url, string apiKey, Token? token) => JsonSerializer.Serialize(new
    {
        url,
        apiKey,
        clientId = token?.ClientId ?? "",
        clientSecret = token?.ClientSecret ?? "",
    });

    public static string QrSvg(string text)
    {
        using var data = QRCodeGenerator.GenerateQrCode(text, QRCodeGenerator.ECCLevel.M);
        return new SvgQRCode(data).GetGraphic(8, "#000000", "#ffffff", drawQuietZones: true, sizingMode: SvgQRCode.SizingMode.ViewBoxAttribute);
    }
}

public static class AppDeviceEndpoints
{
    public const string AccessJwtHeader = "Cf-Access-Jwt-Assertion";

    /// <summary>
    /// Not part of the app API: only the owner in the browser gets the credentials, never a device with its service
    /// token (Symfonium's or the app's own, which reach the web app as well).
    /// </summary>
    public static void MapAppDevices(this IEndpointRouteBuilder app)
    {
        app.MapGet("/devices/{name}/setup.json", (string name, HttpContext http, AppDevices devices) =>
            Setup(name, http, devices) is { } json ? Results.Text(json, "application/json") : Results.NotFound())
            .ExcludeFromDescription();
        app.MapGet("/devices/{name}/qr.svg", (string name, HttpContext http, AppDevices devices) =>
            Setup(name, http, devices) is { } json ? Results.Text(AppDevices.QrSvg(json), "image/svg+xml") : Results.NotFound())
            .ExcludeFromDescription();
    }

    private static string? Setup(string name, HttpContext http, AppDevices devices)
    {
        http.Response.Headers.CacheControl = "no-store";
        http.Response.Headers["Cross-Origin-Resource-Policy"] = "same-origin";
        http.Response.Headers.XContentTypeOptions = "nosniff";
        if (!IsPerson(http)) return null;
        return devices.SetupJson(name, $"{http.Request.Scheme}://{http.Request.Host}");
    }

    /// <summary>
    /// Whether the request comes from a person (a login at Cloudflare Access) rather than a service token. Cloudflare
    /// sets the Access JWT on every request it lets through; the port is only reachable through the tunnel, so its
    /// claims are taken as they are (the signature is Cloudflare's business here, as for the whole web app). A login
    /// has an email, a service token a common_name. Without the header there is no Access in front (local
    /// development), and whoever reaches the web app is its owner.
    /// </summary>
    internal static bool IsPerson(HttpContext http)
    {
        var header = http.Request.Headers[AccessJwtHeader].ToString();
        if (string.IsNullOrEmpty(header)) return true;
        var parts = header.Split('.');
        if (parts.Length != 3) return false;
        try
        {
            using var payload = JsonDocument.Parse(WebEncoders.Base64UrlDecode(parts[1]));
            var root = payload.RootElement;
            return root.ValueKind == JsonValueKind.Object
                && root.TryGetProperty("email", out var email) && email.ValueKind == JsonValueKind.String
                && !string.IsNullOrWhiteSpace(email.GetString())
                && !root.TryGetProperty("common_name", out _);
        }
        catch (Exception e) when (e is FormatException or JsonException)
        {
            return false;
        }
    }
}
