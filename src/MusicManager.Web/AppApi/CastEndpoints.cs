using System.Security.Cryptography;
using System.Text;
using Microsoft.Extensions.Options;
using MusicManager.Core.Catalog;
using MusicManager.Core.Configuration;
using MusicManager.Web.Media;

namespace MusicManager.Web.AppApi;

/// <summary>
/// Streams and covers for a Cast device (Chromecast built into a speaker, e.g. JBL Link) under <c>/cast</c>. Such a
/// device fetches the URL the app hands it by itself and cannot send the app key or the Cloudflare Access token, so the
/// URL carries its own permission: an expiry and a signature the app makes with a key derived from the app key
/// (<see cref="CastLinks"/>). Behind Cloudflare Access, <c>/cast/*</c> needs a bypass rule; the signature protects it.
/// </summary>
public static class CastEndpoints
{
    /// <summary>Client name in the stream log.</summary>
    public const string ClientName = "Cast";

    public static void MapCastEndpoints(this IEndpointRouteBuilder app)
    {
        var cast = app.MapGroup("/cast").DisableAntiforgery().ExcludeFromDescription();

        // Always the original: the library's AAC in M4A plays on every Cast device, with ranges for seeking.
        cast.MapMethods("/songs/{id}/stream", ["GET", "HEAD"], async (string id, long? exp, string? sig, HttpContext http,
            IOptions<MusicManagerOptions> options, MediaCatalog catalog, CancellationToken ct) =>
        {
            Prepare(http);
            if (!CastLinks.Verify(options.Value.AppApiKey, CastLinks.Song, id, exp, sig, DateTimeOffset.UtcNow)) return Forbidden();
            if ((await catalog.GetAsync(ct)).Song(id) is not { } song) return Results.NotFound();
            return SongMedia.Serve(http, song, new StreamRequest(Format: "raw", Client: ClientName)) ?? Results.NotFound();
        });

        cast.MapGet("/covers/{id}", async (string id, int? size, long? exp, string? sig, HttpContext http,
            IOptions<MusicManagerOptions> options, MediaCatalog catalog, CancellationToken ct) =>
        {
            Prepare(http);
            if (!CastLinks.Verify(options.Value.AppApiKey, CastLinks.Cover, id, exp, sig, DateTimeOffset.UtcNow)) return Forbidden();
            return await SongMedia.CoverAsync(http, await catalog.GetAsync(ct), id, size) ?? Results.NotFound();
        });
    }

    private static IResult Forbidden() => Results.StatusCode(StatusCodes.Status403Forbidden);

    /// <summary>
    /// No HTML error pages (the device wants audio or nothing), and readable from the receiver's page: a Cast receiver is
    /// a web page on gstatic.com, and some load media with fetch, which needs CORS.
    /// </summary>
    private static void Prepare(HttpContext http)
    {
        AppApiEndpoints.DisableStatusPages(http);
        http.Response.Headers.AccessControlAllowOrigin = "*";
        http.Response.Headers.AccessControlExposeHeaders = "Content-Length, Content-Range, Accept-Ranges";
    }
}

/// <summary>
/// Signatures of the <c>/cast</c> URLs. The key is derived from the app key (HMAC-SHA256 of
/// <see cref="Purpose"/> with the app key), so the app can sign without asking the server and a leaked URL gives away
/// neither the app key nor more than that one song or cover until it expires. The app does the same
/// (<c>CastLinks.kt</c>); both must stay in step.
/// </summary>
public static class CastLinks
{
    public const string Purpose = "music-manager-cast";
    public const string Song = "song";
    public const string Cover = "cover";

    /// <summary>The longest validity the server accepts: a queue on the speaker can run for a day or two.</summary>
    public static readonly TimeSpan MaxValidity = TimeSpan.FromDays(8);

    public static string Sign(string appKey, string kind, string id, long expires)
    {
        var key = HMACSHA256.HashData(Encoding.UTF8.GetBytes(appKey), Encoding.UTF8.GetBytes(Purpose));
        var signature = HMACSHA256.HashData(key, Encoding.UTF8.GetBytes($"{kind}:{id}:{expires}"));
        return Convert.ToBase64String(signature).TrimEnd('=').Replace('+', '-').Replace('/', '_');
    }

    /// <summary>Whether <paramref name="signature"/> fits and the URL has not expired (nor lives suspiciously long).</summary>
    public static bool Verify(string? appKey, string kind, string id, long? expires, string? signature, DateTimeOffset now)
    {
        // Without an app key there is no key to sign with: the cast URLs are off like the app API.
        if (string.IsNullOrEmpty(appKey) || expires is not { } exp || string.IsNullOrEmpty(signature)) return false;
        var nowSeconds = now.ToUnixTimeSeconds();
        if (exp < nowSeconds || exp > nowSeconds + (long)MaxValidity.TotalSeconds) return false;
        return CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(Sign(appKey, kind, id, exp)), Encoding.ASCII.GetBytes(signature));
    }
}
