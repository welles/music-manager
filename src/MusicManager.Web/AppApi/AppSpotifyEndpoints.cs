using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Catalog;
using MusicManager.Core.Data;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;

namespace MusicManager.Web.AppApi;

public sealed record SpotifyAccountDto(
    string UserId, string? DisplayName, bool CanWritePlaylists, bool CanReadLikedSongs, bool MissingPlaylistEnabled, string? MissingPlaylistId);

public sealed record SpotifySyncDto(bool Running, string? Current, DateTimeOffset? LastRun);

public sealed record SpotifyMissingDto(int? Count, string? Error, DateTimeOffset At);

/// <summary>A Spotify playlist kept in step; <c>PlaylistId</c> is its ID in the player ("pl-spotify-…").</summary>
public sealed record SpotifyPlaylistDto(
    int Id, string PlaylistId, string SpotifyId, string Name, string? OwnerName, string? Description, int Tracks, int Matched,
    DateTimeOffset? SyncedAt, string? SyncError);

public sealed record SpotifyOverviewDto(
    bool Configured, SpotifyAccountDto? Account, SpotifySyncDto Sync, SpotifyMissingDto? Missing, string MissingPlaylistName,
    IReadOnlyList<SpotifyPlaylistDto> Playlists, bool MusicFab);

/// <summary>A playlist of the account that could be added; <c>Readable</c>: Spotify gives out its tracks (own or shared).</summary>
public sealed record SpotifyAvailableDto(string SpotifyId, string Name, string? OwnerName, int Tracks, bool Readable, bool Added);

/// <summary>A track of a Spotify playlist; <c>SongId</c> when the library has it (playable), else as Spotify lists it.</summary>
public sealed record SpotifyTrackDto(
    int Position, string Title, string Artist, string? Album, int? DurationMs, string? ImageUrl, string? SpotifyTrackId, string? SongId);

public sealed record SpotifyPlaylistDetailDto(SpotifyPlaylistDto Playlist, IReadOnlyList<SpotifyTrackDto> Tracks);

public sealed record SpotifyAddRequest(string? SpotifyId);

public sealed record SpotifyMissingRequest(bool Enabled);

public sealed record MusicFabTrackRequest(string? SpotifyTrackId, int? PlaylistId);

/// <summary>
/// The Spotify playlists of the web page "Playlists" in the app: the account, the playlists kept in step (add, remove,
/// sync), the playlist of missing tracks, and a missing track handed to MusicFab. Logging in to Spotify stays on the web
/// page (the app opens it in the browser): it needs Spotify's redirect back to the server.
/// </summary>
public static class AppSpotifyEndpoints
{
    public static void MapAppSpotify(this RouteGroupBuilder api)
    {
        api.MapGet("/spotify", async (SpotifyUserClient spotify, SpotifyPlaylistSync sync, MusicFabRequests musicFab, MediaCatalog catalog,
            IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            var account = await spotify.AccountAsync(ct);
            var snapshot = await catalog.GetAsync(ct);
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var playlists = await db.SpotifyPlaylists.AsNoTracking().Include(p => p.Tracks).OrderBy(p => p.Name).ToListAsync(ct);
            var missing = sync.MissingState;
            return AppApiEndpoints.Json(new SpotifyOverviewDto(
                spotify.IsConfigured,
                account == null ? null : new SpotifyAccountDto(account.UserId, account.DisplayName, account.CanWritePlaylists, account.CanReadLikedSongs,
                    account.MissingPlaylistEnabled, account.MissingPlaylistId),
                new SpotifySyncDto(sync.State.Running, sync.State.Current, sync.State.LastRun),
                missing == null ? null : new SpotifyMissingDto(missing.Count, missing.Error, missing.At),
                SpotifyPlaylistSync.MissingPlaylistName,
                playlists.Select(p => Dto(p, SpotifyPlaylistIds.Songs(p, snapshot).Count)).ToList(),
                musicFab.IsConfigured));
        });

        // The account's playlists to choose from; the liked songs first when the login may read them.
        api.MapGet("/spotify/available", async (SpotifyUserClient spotify, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            if (await spotify.AccountAsync(ct) is not { } account) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Nicht mit Spotify verbunden");
            try
            {
                var lists = await spotify.MyPlaylistsAsync(ct);
                if (account.CanReadLikedSongs) lists.Insert(0, await spotify.LikedSongsAsync(ct));
                await using var db = await dbFactory.CreateDbContextAsync(ct);
                var added = (await db.SpotifyPlaylists.Select(p => p.SpotifyId).ToListAsync(ct)).ToHashSet();
                // Not the playlist of missing tracks the Music Manager keeps itself (as on the web page).
                return AppApiEndpoints.Json(lists.Where(l => l.Id != account.MissingPlaylistId).Select(l => new SpotifyAvailableDto(l.Id, l.Name, l.OwnerName, l.TrackCount,
                    l.Id == SpotifyUserClient.LikedSongsId || SpotifyPlaylistSync.Readable(l, account.UserId), added.Contains(l.Id))).ToList());
            }
            catch (Exception e) when (e is SpotifyException or HttpRequestException or TaskCanceledException && !ct.IsCancellationRequested)
            {
                return AppApiEndpoints.Error(StatusCodes.Status502BadGateway, e is SpotifyException ? e.Message : $"Spotify nicht erreichbar: {e.Message}");
            }
        });

        api.MapPost("/spotify/playlists", async (SpotifyAddRequest body, SpotifyUserClient spotify, SpotifyPlaylistSync sync, MediaCatalog catalog,
            IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            if (string.IsNullOrWhiteSpace(body.SpotifyId)) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "spotifyId is required");
            if (await spotify.AccountAsync(ct) is not { } account) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Nicht mit Spotify verbunden");
            await using (var db = await dbFactory.CreateDbContextAsync(ct))
            {
                if (await db.SpotifyPlaylists.AnyAsync(p => p.SpotifyId == body.SpotifyId, ct))
                    return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Playlist ist schon dabei");
            }

            try
            {
                var info = body.SpotifyId == SpotifyUserClient.LikedSongsId ? await spotify.LikedSongsAsync(ct) : await spotify.PlaylistAsync(body.SpotifyId, ct);
                if (info.Id != SpotifyUserClient.LikedSongsId && !SpotifyPlaylistSync.Readable(info, account.UserId))
                    return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Spotify gibt die Titel nur für eigene und gemeinsame Playlists heraus");
                // Not cancelled with the request: it saves the playlist and fetches its tracks.
                var playlist = await sync.AddAsync(info, CancellationToken.None);
                var snapshot = await catalog.GetAsync(CancellationToken.None);
                await using var db = await dbFactory.CreateDbContextAsync(CancellationToken.None);
                var stored = await db.SpotifyPlaylists.AsNoTracking().Include(p => p.Tracks).FirstAsync(p => p.Id == playlist.Id, CancellationToken.None);
                return AppApiEndpoints.Json(Dto(stored, SpotifyPlaylistIds.Songs(stored, snapshot).Count));
            }
            catch (Exception e) when (e is SpotifyException or HttpRequestException or TaskCanceledException && !ct.IsCancellationRequested)
            {
                return AppApiEndpoints.Error(StatusCodes.Status502BadGateway, e is SpotifyException ? e.Message : $"Spotify nicht erreichbar: {e.Message}");
            }
        });

        api.MapGet("/spotify/playlists/{id:int}", async (int id, MediaCatalog catalog, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var playlist = await db.SpotifyPlaylists.AsNoTracking().Include(p => p.Tracks).FirstOrDefaultAsync(p => p.Id == id, ct);
            if (playlist == null) return AppApiEndpoints.NotFound("Playlist");
            var snapshot = await catalog.GetAsync(ct);
            var matcher = SpotifyMatcher.For(snapshot);
            var tracks = playlist.Tracks.OrderBy(t => t.Position).Select(t => new SpotifyTrackDto(
                t.Position, t.Title, string.Join(", ", t.Artists), t.Album, t.DurationMs, t.ImageUrl, t.SpotifyTrackId, matcher.Match(t)?.Id)).ToList();
            return AppApiEndpoints.Json(new SpotifyPlaylistDetailDto(Dto(playlist, tracks.Count(t => t.SongId != null)), tracks));
        });

        // Out of the Music Manager (and the players); on Spotify it stays as it is.
        api.MapDelete("/spotify/playlists/{id:int}", async (int id, SpotifyPlaylistSync sync, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            await using (var db = await dbFactory.CreateDbContextAsync(ct))
            {
                if (!await db.SpotifyPlaylists.AnyAsync(p => p.Id == id, ct)) return AppApiEndpoints.NotFound("Playlist");
            }

            await sync.RemoveAsync(id, CancellationToken.None);
            return Results.NoContent();
        });

        api.MapPost("/spotify/sync", (SpotifyPlaylistSync sync) =>
        {
            sync.Request();
            return Results.Accepted();
        });

        api.MapPut("/spotify/missing", async (SpotifyMissingRequest body, SpotifyUserClient spotify, SpotifyPlaylistSync sync, CancellationToken ct) =>
        {
            if (await spotify.AccountAsync(ct) is not { } account) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Nicht mit Spotify verbunden");
            await spotify.SetMissingPlaylistAsync(body.Enabled, ct);
            if (body.Enabled && account.CanWritePlaylists) sync.Request();
            return Results.NoContent();
        });

        // The login is deleted; the playlists stay with their last state but are no longer synced.
        api.MapPost("/spotify/disconnect", async (SpotifyUserClient spotify, CancellationToken ct) =>
        {
            await spotify.DisconnectAsync(ct);
            return Results.NoContent();
        });

        // A missing track: MusicFab downloads it from Spotify into the inbox.
        api.MapPost("/spotify/musicfab", async (MusicFabTrackRequest body, MusicFabRequests musicFab, IDbContextFactory<AppDbContext> dbFactory,
            CancellationToken ct) =>
        {
            if (!musicFab.IsConfigured) return AppApiEndpoints.Error(StatusCodes.Status409Conflict, "MusicFab ist nicht eingerichtet");
            if (string.IsNullOrWhiteSpace(body.SpotifyTrackId) || !body.SpotifyTrackId.All(char.IsLetterOrDigit))
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "spotifyTrackId is required");
            string? name = null;
            if (body.PlaylistId is { } playlistId)
            {
                await using var db = await dbFactory.CreateDbContextAsync(ct);
                name = await db.SpotifyPlaylists.Where(p => p.Id == playlistId).Select(p => p.Name).FirstOrDefaultAsync(ct);
            }

            try
            {
                await musicFab.RequestAsync($"https://open.spotify.com/track/{body.SpotifyTrackId}", name == null ? "Spotify" : $"Spotify-Playlist „{name}“",
                    CancellationToken.None);
            }
            catch (MusicFabException e)
            {
                return AppApiEndpoints.Error(StatusCodes.Status502BadGateway, e.Message);
            }

            return Results.NoContent();
        });
    }

    private static SpotifyPlaylistDto Dto(SpotifyPlaylist p, int matched) => new(
        p.Id, SpotifyPlaylistIds.Format(p.Id), p.SpotifyId, p.Name, p.OwnerName, p.Description, p.Tracks.Count, matched, p.SyncedAt, p.SyncError);
}
