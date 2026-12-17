using System.Text.Json;
using System.Text.Json.Serialization;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Diagnostics;
using Microsoft.Extensions.Options;
using MusicManager.Core.Catalog;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Web.Media;
using MusicManager.Web.Subsonic;

namespace MusicManager.Web.AppApi;

/// <summary>
/// The Music Manager app's own API under <c>/api/v1</c>: JSON over plain REST, authenticated with
/// <see cref="MusicManagerOptions.AppApiKey"/> as <c>Authorization: Bearer …</c>. It is the general API of the native
/// frontend (player now, management later); the OpenSubsonic API under <c>/rest</c> stays for other players.
/// </summary>
public static class AppApiEndpoints
{
    /// <summary>Raised when the API changes in a way an older app must know about.</summary>
    public const int ApiVersion = 1;

    /// <summary>Header with the client's name, for the play history (like Subsonic's <c>c</c>).</summary>
    public const string ClientHeader = "X-Client-Name";

    private const string DefaultClient = "Music Manager App";
    private const int MaxSearch = 200;

    public static void MapAppApi(this IEndpointRouteBuilder app)
    {
        var api = app.MapGroup("/api/v1").AddEndpointFilter(Authenticate).DisableAntiforgery().ExcludeFromDescription();

        api.MapGet("/info", (AppRelease release, IOptions<MusicManagerOptions> options) =>
            Json(new InfoDto(ApiVersion, AppVersion.Display, release.Get(), options.Value.CastUrl.NullIfEmptyText()?.TrimEnd('/'))));

        api.MapGet("/artists", async (MediaCatalog catalog, UserDataStore users, SongReportService reports, CancellationToken ct) =>
        {
            var mapper = new AppMapper(await users.GetAsync(ct), await reports.OpenSongIdsAsync(ct));
            return Json((await catalog.GetAsync(ct)).AlbumArtists.Select(a => mapper.Artist(a)).ToList());
        });

        api.MapGet("/artists/{id}", async (string id, MediaCatalog catalog, UserDataStore users, SongReportService reports, CancellationToken ct) =>
        {
            var artist = (await catalog.GetAsync(ct)).Artist(id);
            if (artist == null) return NotFound("Artist");
            // Artists that are only track artists show the albums they appear on.
            var albums = artist.Albums.Count > 0 ? artist.Albums : artist.AppearsOn;
            return Json(new AppMapper(await users.GetAsync(ct), await reports.OpenSongIdsAsync(ct)).Artist(artist, albums));
        });

        api.MapGet("/albums", async (string? sort, int? offset, int? limit, MediaCatalog catalog, UserDataStore users, SongReportService reports, CancellationToken ct) =>
        {
            var user = await users.GetAsync(ct);
            if (SortAlbums((await catalog.GetAsync(ct)).Albums, user, sort ?? "alphabetical") is not { } albums)
                return Error(StatusCodes.Status400BadRequest, $"Unknown sort: {sort}");
            var mapper = new AppMapper(user, await reports.OpenSongIdsAsync(ct));
            return Json(albums.Skip(Math.Max(0, offset ?? 0)).Take(Math.Clamp(limit ?? 100, 0, 1000)).Select(a => mapper.Album(a)).ToList());
        });

        api.MapGet("/albums/{id}", async (string id, MediaCatalog catalog, UserDataStore users, SongReportService reports, CancellationToken ct) =>
            (await catalog.GetAsync(ct)).Album(id) is { } album
                ? Json(new AppMapper(await users.GetAsync(ct), await reports.OpenSongIdsAsync(ct)).Album(album, withSongs: true))
                : NotFound("Album"));

        api.MapGet("/songs/{id}", async (string id, MediaCatalog catalog, UserDataStore users, SongReportService reports, CancellationToken ct) =>
            (await catalog.GetAsync(ct)).Song(id) is { } song ? Json(new AppMapper(await users.GetAsync(ct), await reports.OpenSongIdsAsync(ct)).Song(song)) : NotFound("Song"));

        api.MapGet("/search", async (string? q, int? limit, MediaCatalog catalog, UserDataStore users, SongReportService reports, CancellationToken ct) =>
        {
            var query = (q ?? "").Trim();
            var take = Math.Clamp(limit ?? 50, 0, MaxSearch);
            if (query.Length == 0) return Json(new SearchResultDto([], [], []));
            var snapshot = await catalog.GetAsync(ct);
            var mapper = new AppMapper(await users.GetAsync(ct), await reports.OpenSongIdsAsync(ct));
            return Json(new SearchResultDto(
                snapshot.SearchArtists(query).Take(take).Select(a => mapper.Artist(a)).ToList(),
                snapshot.SearchAlbums(query).Take(take).Select(a => mapper.Album(a)).ToList(),
                snapshot.SearchSongs(query).Take(take).Select(mapper.Song).ToList()));
        });

        // Music Manager's own playlists first, then the Spotify ones, then those made in the clients.
        api.MapGet("/playlists", async (HttpContext http, MediaCatalog catalog, UserDataStore users, PlaylistStore playlists, SongReportService reports, CancellationToken ct) =>
        {
            var snapshot = await catalog.GetAsync(ct);
            var user = await users.GetAsync(ct);
            var mapper = new AppMapper(user, await reports.OpenSongIdsAsync(ct));
            var smart = SmartPlaylists.Listed(snapshot, user).Select(x => mapper.Smart(x.Playlist, x.Songs, withSongs: false));
            var spotify = (await SubsonicEndpoints.SpotifyPlaylistsAsync(http.RequestServices, null, ct))
                .Select(p => mapper.Spotify(p, SpotifyPlaylistIds.Songs(p, snapshot), withSongs: false));
            var own = (await playlists.ListAsync(ct)).Select(p => mapper.User(p, snapshot, withSongs: false));
            return Json(smart.Concat(spotify).Concat(own).ToList());
        });

        api.MapGet("/playlists/{id}", async (string id, HttpContext http, MediaCatalog catalog, UserDataStore users, PlaylistStore playlists, SongReportService reports,
            CancellationToken ct) =>
        {
            var snapshot = await catalog.GetAsync(ct);
            var user = await users.GetAsync(ct);
            var mapper = new AppMapper(user, await reports.OpenSongIdsAsync(ct));
            if (SmartPlaylists.Find(id) is { } smart) return Json(mapper.Smart(smart, SmartPlaylists.Songs(smart, snapshot, user), withSongs: true));
            if (SpotifyPlaylistIds.Parse(id) is { } spotifyId)
            {
                return (await SubsonicEndpoints.SpotifyPlaylistsAsync(http.RequestServices, spotifyId, ct)).FirstOrDefault() is { } spotify
                    ? Json(mapper.Spotify(spotify, SpotifyPlaylistIds.Songs(spotify, snapshot), withSongs: true))
                    : NotFound("Playlist");
            }

            return CatalogIds.ParsePlaylist(id) is { } key && await playlists.GetAsync(key, ct) is { } playlist
                ? Json(mapper.User(playlist, snapshot, withSongs: true))
                : NotFound("Playlist");
        });

        // The original (with ranges), or transcoded: format (mp3, opus, aac, raw), maxBitRate (kbit/s), offset (seconds).
        api.MapMethods("/songs/{id}/stream", ["GET", "HEAD"], async (string id, string? format, int? maxBitRate, int? offset, HttpContext http,
            MediaCatalog catalog, CancellationToken ct) =>
        {
            if ((await catalog.GetAsync(ct)).Song(id) is not { } song) return NotFound("Song");
            DisableStatusPages(http);
            return SongMedia.Serve(http, song, new StreamRequest(format, maxBitRate, offset, Client: Client(http))) ?? NotFound("File");
        });

        api.MapGet("/covers/{id}", async (string id, int? size, HttpContext http, MediaCatalog catalog, CancellationToken ct) =>
        {
            DisableStatusPages(http);
            if (await SongMedia.CoverAsync(http, await catalog.GetAsync(ct), id, size) is { } cover) return cover;
            // Not kept by the app's image cache: the cover may come later (a new album, a cover added in the web app).
            http.Response.Headers.CacheControl = "no-store";
            return NotFound("Cover");
        });

        api.MapPut("/favorites/{id}", async (string id, HttpContext http, MediaCatalog catalog, UserDataStore users, PlayHistoryService history) =>
        {
            if (!Exists(await catalog.GetAsync(http.RequestAborted), id)) return NotFound("Item");
            var added = await users.StarAsync([id], http.RequestAborted);
            // Not cancelled with the request: the star is already set, a repeated one would not record it again.
            await history.RecordAsync(PlayEventKind.Starred, added, DateTimeOffset.UtcNow, Client(http), CancellationToken.None);
            return Results.NoContent();
        });

        // An explicit unstar: never a report (the app has its own button for that, unlike Symfonium in the car).
        api.MapDelete("/favorites/{id}", async (string id, HttpContext http, UserDataStore users, PlayHistoryService history) =>
        {
            if (!CatalogIds.IsItem(id)) return NotFound("Item");
            var removed = await users.UnstarAsync([id], http.RequestAborted);
            await history.RecordAsync(PlayEventKind.Unstarred, removed.Select(s => s.ItemId), DateTimeOffset.UtcNow, Client(http), CancellationToken.None);
            return Results.NoContent();
        });

        // Flags the song for a later check ("Meldungen" page), optionally with a note.
        api.MapPost("/songs/{id}/report", async (string id, ReportRequest? body, HttpContext http, MediaCatalog catalog,
            SongReportService reports, PlayHistoryService history) =>
        {
            if ((await catalog.GetAsync(http.RequestAborted)).Song(id) == null) return NotFound("Song");
            if (body?.Note is { Length: > MaxNote }) return Error(StatusCodes.Status400BadRequest, $"Note longer than {MaxNote} characters");
            var now = DateTimeOffset.UtcNow;
            // Not cancelled with the request: a report that was saved must also be in the history.
            var report = await reports.ReportAsync(id, body?.Note, now, CancellationToken.None);
            await history.RecordAsync(PlayEventKind.Reported, [id], now, Client(http), CancellationToken.None);
            return Json(new ReportDto(report.Id, report.SongId, report.Count, report.Note));
        });

        // Takes the last report back ("Rückgängig" right after reporting).
        api.MapDelete("/reports/{id:int}", async (int id, SongReportService reports, PlayHistoryService history, CancellationToken ct) =>
        {
            var report = (await reports.GetAsync(0, ct)).FirstOrDefault(r => r.Id == id);
            if (report == null || !await reports.WithdrawAsync(id, CancellationToken.None)) return NotFound("Report");
            await history.RemoveLastAsync(PlayEventKind.Reported, report.SongId, CancellationToken.None);
            return Results.NoContent();
        });

        // "started" = now playing (a start, which becomes a skip without a play), "played" = counted as played.
        api.MapPost("/plays", async (PlayRequest body, HttpContext http, MediaCatalog catalog, UserDataStore users, PlayHistoryService history) =>
        {
            // The JSON may lack the ID although the record says otherwise.
            if (string.IsNullOrEmpty(body.SongId)) return Error(StatusCodes.Status400BadRequest, "songId missing");
            if ((await catalog.GetAsync(http.RequestAborted)).Song(body.SongId) == null) return NotFound("Song");
            var now = DateTimeOffset.UtcNow;
            var at = body.At is > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(Math.Min(body.At.Value, now.ToUnixTimeMilliseconds())) : now;
            switch (body.Event)
            {
                case "started":
                    await history.RecordAsync(PlayEventKind.Started, [body.SongId], at, Client(http), http.RequestAborted);
                    break;
                case "played":
                    await users.ScrobbleAsync([(body.SongId, at)], http.RequestAborted);
                    // Counted already: a repeated play would count it twice, so the history is written in any case.
                    await history.RecordAsync(PlayEventKind.Played, [(body.SongId, at)], Client(http), CancellationToken.None);
                    break;
                default:
                    return Error(StatusCodes.Status400BadRequest, $"Unknown event: {body.Event}");
            }

            return Results.NoContent();
        });

        // Overview and statistics of the management part.
        api.MapAppAdmin(value => Json(value));
        api.MapAppReports();
        api.MapAppReview();
        api.MapAppDuplicates();
        api.MapAppManualTagging();
        api.MapAppTrash();
        api.MapAppRules();
        api.MapAppSettings();
        api.MapAppSpotify();
        api.MapAppRetag();
        api.MapAppLibrary();
        api.MapAppLibraryDuplicates();
        api.MapAppMaintenance();

        // The APK the app updates itself with.
        api.MapGet("/app/apk", (AppRelease release) => ApkResult(release));
    }

    /// <summary>
    /// The APK for the first install, linked from the web app's settings. Outside <c>/api/v1</c>: protected like the
    /// web app itself (Cloudflare Access), without the app key.
    /// </summary>
    public static void MapAppDownload(this IEndpointRouteBuilder app) =>
        app.MapGet($"/app/{AppRelease.ApkName}", (AppRelease release) => ApkResult(release)).ExcludeFromDescription();

    private static IResult ApkResult(AppRelease release) => release.Get() == null
        ? NotFound("App")
        : Results.File(release.ApkPath, "application/vnd.android.package-archive", AppRelease.ApkName, enableRangeProcessing: true);

    private static async ValueTask<object?> Authenticate(EndpointFilterInvocationContext context, EndpointFilterDelegate next)
    {
        var http = context.HttpContext;
        DisableStatusPages(http);
        var configured = http.RequestServices.GetRequiredService<IOptions<MusicManagerOptions>>().Value.AppApiKey;
        if (string.IsNullOrEmpty(configured)) return Error(StatusCodes.Status401Unauthorized, "The app API is off (no MusicManager__AppApiKey)");
        var header = http.Request.Headers.Authorization.ToString();
        const string scheme = "Bearer ";
        if (!header.StartsWith(scheme, StringComparison.OrdinalIgnoreCase) || !KeyEquals(header[scheme.Length..].Trim(), configured))
            return Error(StatusCodes.Status401Unauthorized, "Invalid API key");
        return await next(context);
    }

    /// <summary>Constant-time comparison (hashes first, so the length does not leak either).</summary>
    private static bool KeyEquals(string given, string expected) =>
        CryptographicOperations.FixedTimeEquals(SHA256.HashData(Encoding.UTF8.GetBytes(given)), SHA256.HashData(Encoding.UTF8.GetBytes(expected)));

    /// <summary>Errors and empty responses (e.g. 416 on a range request) must not be replaced by the HTML error page.</summary>
    internal static void DisableStatusPages(HttpContext http)
    {
        if (http.Features.Get<IStatusCodePagesFeature>() is { } statusPages) statusPages.Enabled = false;
    }

    private static string Client(HttpContext http) =>
        http.Request.Headers[ClientHeader].ToString() is { Length: > 0 } name ? name : DefaultClient;

    internal static IResult Error(int status, string message) => Results.Json(new ErrorDto(message), JsonOptions, statusCode: status);

    /// <summary>The app API's JSON: camelCase, absent values left out. Only here, other endpoints keep their shape.</summary>
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    internal static IResult Json<T>(T value) => Results.Json(value, JsonOptions);

    /// <summary>Longest note a report keeps.</summary>
    private const int MaxNote = 2000;

    /// <summary>Whether a song, album or artist with this ID is in the library (only those can be favorites).</summary>
    private static bool Exists(CatalogSnapshot catalog, string id) =>
        CatalogIds.IsItem(id) && (catalog.Song(id) != null || catalog.Album(id) != null || catalog.Artist(id) != null);

    internal static IResult NotFound(string what) => Error(StatusCodes.Status404NotFound, $"{what} not found");

    /// <summary>Albums in the requested order: alphabetical (by artist, the catalog order), name, newest, recent, frequent, starred, random.</summary>
    private static IEnumerable<CatalogAlbum>? SortAlbums(IReadOnlyList<CatalogAlbum> albums, UserDataSnapshot user, string sort)
    {
        switch (sort)
        {
            case "alphabetical":
                return albums;
            case "name":
                return albums.OrderBy(a => CatalogIds.NormalizeName(a.Name), StringComparer.Ordinal).ThenBy(a => a.Id, StringComparer.Ordinal);
            case "newest":
                return albums.OrderByDescending(a => a.Created).ThenBy(a => a.Id, StringComparer.Ordinal);
            case "recent":
                return albums.Select(a => (Album: a, user.Plays(a).LastPlayed)).Where(x => x.LastPlayed != null)
                    .OrderByDescending(x => x.LastPlayed).ThenBy(x => x.Album.Id, StringComparer.Ordinal).Select(x => x.Album);
            case "frequent":
                return albums.Select(a => (Album: a, Plays: user.Plays(a))).Where(x => x.Plays.Count > 0)
                    .OrderByDescending(x => x.Plays.Count).ThenByDescending(x => x.Plays.LastPlayed).ThenBy(x => x.Album.Id, StringComparer.Ordinal)
                    .Select(x => x.Album);
            case "starred":
                return albums.Select(a => (Album: a, Starred: user.Starred(a.Id))).Where(x => x.Starred != null)
                    .OrderByDescending(x => x.Starred).ThenBy(x => x.Album.Id, StringComparer.Ordinal).Select(x => x.Album);
            case "random":
                var shuffled = albums.ToArray();
                Random.Shared.Shuffle(shuffled);
                return shuffled;
            default:
                return null;
        }
    }
}
