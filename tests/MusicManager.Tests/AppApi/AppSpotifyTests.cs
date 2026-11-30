using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The Spotify playlists in the app.</summary>
public class AppSpotifyTests
{
    [Fact]
    public async Task PlaylistsAreListedWithTheirTracksMatchedAndCanBeRemoved()
    {
        using var app = new SubsonicTestHost();
        await app.SeedAsync([
            new LibraryEntry
            {
                RelativePath = "X/Album/1.m4a", SongId = "tr-1", Title = "Eins", Artist = "X", Artists = ["X"], AlbumArtist = "X", AlbumArtists = ["X"],
                Album = "Album", TrackNumber = 1, DurationSeconds = 200, FileSize = 1000, AddedAt = DateTimeOffset.UtcNow,
            },
        ]);
        int id;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var playlist = new SpotifyPlaylist
            {
                SpotifyId = "sp1", Name = "Mix", OwnerName = "Me", SyncedAt = DateTimeOffset.UtcNow,
                Tracks =
                [
                    new SpotifyPlaylistTrack { Position = 0, SpotifyTrackId = "t1", Title = "Eins", Artists = ["X"], Album = "Album", DurationMs = 200_000 },
                    new SpotifyPlaylistTrack { Position = 1, SpotifyTrackId = "t2", Title = "Fehlt", Artists = ["Y"], DurationMs = 180_000 },
                ],
            };
            db.SpotifyPlaylists.Add(playlist);
            await db.SaveChangesAsync();
            id = playlist.Id;
        }

        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        var overview = await client.GetFromJsonAsync<JsonElement>("/api/v1/spotify");
        Assert.False(overview.TryGetProperty("account", out _));
        var listed = Assert.Single(overview.GetProperty("playlists").EnumerateArray());
        Assert.Equal(2, listed.GetProperty("tracks").GetInt32());
        Assert.Equal(1, listed.GetProperty("matched").GetInt32());
        Assert.Equal($"pl-spotify-{id}", listed.GetProperty("playlistId").GetString());

        var detail = await client.GetFromJsonAsync<JsonElement>($"/api/v1/spotify/playlists/{id}");
        var tracks = detail.GetProperty("tracks").EnumerateArray().ToList();
        Assert.Equal("tr-1", tracks[0].GetProperty("songId").GetString());
        Assert.False(tracks[1].TryGetProperty("songId", out _));

        // Without a login nothing can be added or chosen; without MusicFab nothing can be loaded.
        Assert.Equal(HttpStatusCode.Conflict, (await client.GetAsync("/api/v1/spotify/available")).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/api/v1/spotify/playlists", new { spotifyId = "sp2" })).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/api/v1/spotify/musicfab", new { spotifyTrackId = "t2", playlistId = id })).StatusCode);

        // Also without a cached cover (its folder does not exist yet).
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync($"/api/v1/spotify/playlists/{id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync($"/api/v1/spotify/playlists/{id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.DeleteAsync($"/api/v1/spotify/playlists/{id}")).StatusCode);
    }
}
