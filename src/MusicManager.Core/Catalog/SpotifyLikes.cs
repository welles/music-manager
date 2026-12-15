using MusicManager.Core.Data;
using MusicManager.Core.Services;

namespace MusicManager.Core.Catalog;

/// <summary>The Spotify track a reported song was added to the liked songs as; <c>AlreadyLiked</c>: it was there before.</summary>
public sealed record SpotifyLikeResult(string TrackId, string Title, string Artist, bool AlreadyLiked);

/// <summary>
/// Adds a reported song to the liked songs on Spotify, which the owner keeps as a to-do list of songs to download (again).
/// The song is looked up on Spotify by ISRC, else by title and artist; a song that has left the library goes by the title
/// and artist it was reported with.
/// </summary>
public sealed class SpotifyLikes(SpotifyUserClient spotify, MediaCatalog catalog)
{
    public async Task<SpotifyLikeResult> LikeAsync(SongReport report, CancellationToken ct = default)
    {
        var song = (await catalog.GetAsync(ct)).Song(report.SongId);
        return song != null
            ? await LikeAsync(song.Title, [.. song.Artists.Select(a => a.Name), song.DisplayArtist], song.Duration, song.Isrc, ct)
            : await LikeAsync(report.Title ?? "", [report.Artist], null, null, ct);
    }

    public async Task<SpotifyLikeResult> LikeAsync(string title, IReadOnlyList<string?> artists, int? durationSeconds, string? isrc,
        CancellationToken ct = default)
    {
        var account = await spotify.AccountAsync(ct) ?? throw new SpotifyException(null, "Nicht mit Spotify verbunden.");
        if (!account.CanSaveLikedSongs)
            throw new SpotifyException(null, "Die Spotify-Anmeldung darf keine Lieblingssongs speichern. Bitte unter Playlists neu mit Spotify verbinden.");
        if (string.IsNullOrWhiteSpace(title)) throw new SpotifyException(null, "Der Song hat keinen Titel zum Suchen.");

        var track = await FindAsync(title, artists, durationSeconds, isrc, ct)
                    ?? throw new SpotifyException(null, $"„{title}“ ist auf Spotify nicht zu finden.");
        var already = account.CanReadLikedSongs && await spotify.IsLikedAsync(track.Id!, ct);
        if (!already) await spotify.LikeAsync(track.Id!, ct);
        return new SpotifyLikeResult(track.Id!, track.Title, string.Join(", ", track.Artists), already);
    }

    /// <summary>
    /// The Spotify track of the song: the one with its ISRC, else one with the same title (as <see cref="SpotifyMatcher"/>
    /// compares them) and a common artist, the one closest in length; Spotify's first one when none is that close (the
    /// song in the library may be the wrong version, which is why it was reported).
    /// </summary>
    internal async Task<SpotifyTrackInfo?> FindAsync(string title, IReadOnlyList<string?> artists, int? durationSeconds, string? isrc, CancellationToken ct)
    {
        var wantedArtists = SpotifyMatcher.NormalizeArtists(artists);
        var wantedTitle = SpotifyMatcher.NormalizeTitle(title);
        TimeSpan? length = durationSeconds is > 0 ? TimeSpan.FromSeconds(durationSeconds.Value) : null;

        bool SameArtist(SpotifyTrackInfo t) => wantedArtists.Count == 0 || SpotifyMatcher.NormalizeArtists(t.Artists).Overlaps(wantedArtists);

        if (!string.IsNullOrWhiteSpace(isrc))
        {
            // The ISRC filter finds the recording; the artist or title guards against a wrong ISRC in the tags.
            var byIsrc = (await spotify.SearchTracksAsync($"isrc:{isrc.Trim()}", ct))
                .Where(t => t.Id != null && (SameArtist(t) || SpotifyMatcher.NormalizeTitle(t.Title) == wantedTitle)).ToList();
            if (byIsrc.Count > 0) return Closest(byIsrc, length) ?? byIsrc[0];
        }

        var artist = artists.Select(a => a?.Trim()).FirstOrDefault(a => !string.IsNullOrEmpty(a));
        var plainTitle = title.Replace("\"", "").Trim();
        var queries = artist == null
            ? new[] { $"track:\"{plainTitle}\"", plainTitle }
            : [$"track:\"{plainTitle}\" artist:\"{artist.Replace("\"", "")}\"", $"{plainTitle} {artist}"];
        foreach (var query in queries)
        {
            var found = (await spotify.SearchTracksAsync(query.Length > 250 ? query[..250] : query, ct)).Where(t => t.Id != null && SameArtist(t)).ToList();
            var sameTitle = found.Where(t => SpotifyMatcher.NormalizeTitle(t.Title) == wantedTitle).ToList();
            if (sameTitle.Count > 0) return Closest(sameTitle, length) ?? sameTitle[0];
        }

        return null;
    }

    private static SpotifyTrackInfo? Closest(List<SpotifyTrackInfo> tracks, TimeSpan? length) =>
        length == null
            ? null
            : tracks.Where(t => t.DurationMs is > 0 && (TimeSpan.FromMilliseconds(t.DurationMs.Value) - length.Value).Duration() <= SpotifyMatcher.DurationTolerance)
                .MinBy(t => Math.Abs(t.DurationMs!.Value - length.Value.TotalMilliseconds));
}
