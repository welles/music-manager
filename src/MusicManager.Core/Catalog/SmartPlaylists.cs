namespace MusicManager.Core.Catalog;

/// <summary>
/// Playlists that Music Manager keeps by itself: worked out from the library and the user data on every request, read-only
/// for clients. Their IDs ("pl-smart-…") never clash with stored playlists ("pl-{number}").
/// </summary>
/// <param name="Shuffled">
/// Mixed anew on every request: a player takes the order when playback starts and keeps it, so the list is new each time
/// the playlist is started, never in between two songs.
/// </param>
/// <param name="Mood">Set for a mood playlist: the songs whose audio analysis fits the mood.</param>
public sealed record SmartPlaylist(string Id, string Name, string Comment, bool Shuffled, Mood? Mood = null);

public static class SmartPlaylists
{
    public const string Prefix = CatalogIds.PlaylistPrefix + "smart-";

    public static readonly SmartPlaylist All =
        new($"{Prefix}alle", "Alle", "Alle Lieder der Bibliothek, bei jedem Start neu gemischt.", Shuffled: true);

    public static readonly SmartPlaylist NeverPlayed =
        new($"{Prefix}nie-gespielt", "Noch nie gespielt", "Lieder ohne eine einzige Wiedergabe, bei jedem Start neu gemischt.", Shuffled: true);

    public static readonly SmartPlaylist Favorites =
        new($"{Prefix}favoriten", "Favoriten", "Favorisierte Lieder, zuletzt favorisierte zuerst.", Shuffled: false);

    /// <summary>The mood playlists ("pl-smart-stimmung-…"), from the audio analysis.</summary>
    public static readonly IReadOnlyList<SmartPlaylist> MoodPlaylists = Moods.Every
        .Select(m => new SmartPlaylist($"{Prefix}stimmung-{m.Slug}", m.Name, $"{m.Comment} Aus der Audioanalyse, bei jedem Start neu gemischt.", Shuffled: true, m))
        .ToList();

    /// <summary>Mood playlists with fewer songs are not listed (e.g. while the library is still being analyzed).</summary>
    public const int MinMoodSongs = 10;

    public static readonly IReadOnlyList<SmartPlaylist> Every = [All, NeverPlayed, Favorites, .. MoodPlaylists];

    /// <summary>
    /// The playlists to list with their songs: the fixed ones always, a mood playlist from <see cref="MinMoodSongs"/> songs on.
    /// </summary>
    public static List<(SmartPlaylist Playlist, List<CatalogSong> Songs)> Listed(CatalogSnapshot catalog, UserDataSnapshot user, Random? random = null) =>
        Every.Select(p => (p, Songs(p, catalog, user, random))).Where(x => x.p.Mood == null || x.Item2.Count >= MinMoodSongs).ToList();

    public static SmartPlaylist? Find(string? id) => Every.FirstOrDefault(p => p.Id == id);

    /// <summary>The songs of <paramref name="playlist"/> in their order (shuffled ones in a new order each time).</summary>
    public static List<CatalogSong> Songs(SmartPlaylist playlist, CatalogSnapshot catalog, UserDataSnapshot user, Random? random = null)
    {
        List<CatalogSong> songs;
        if (playlist.Mood is { } mood)
        {
            songs = catalog.Songs.Where(s => s.Audio is { } a && mood.Fits(a)).ToList();
        }
        else if (playlist == Favorites)
        {
            songs = user.StarredIds.Select(catalog.Song).OfType<CatalogSong>().ToList();
        }
        else
        {
            // Played = a play the client reported as such (scrobble); a song that was only started and skipped counts as unplayed.
            songs = playlist == NeverPlayed
                ? catalog.Songs.Where(s => user.Plays(s.Id).Count == 0).ToList()
                : catalog.Songs.ToList();
        }

        if (playlist.Shuffled) (random ?? Random.Shared).Shuffle(System.Runtime.InteropServices.CollectionsMarshal.AsSpan(songs));
        return songs;
    }

    /// <summary>
    /// When the content last changed, for clients that reload a playlist only when this moves: always now. The shuffled
    /// ones have a new order each time; for favorites no date says when one was removed (an older star taken back, a
    /// song gone from the library), so "now" is the only value that never misses a change. The lists are cheap to load.
    /// </summary>
    public static DateTimeOffset Changed(DateTimeOffset now) => now;

    /// <summary>A fixed creation date: they have always existed as far as clients are concerned.</summary>
    public static readonly DateTimeOffset Created = new(2026, 11, 15, 0, 0, 0, TimeSpan.Zero);
}

/// <summary>Public IDs of the Spotify playlists Music Manager keeps in step ("pl-spotify-{Id}").</summary>
public static class SpotifyPlaylistIds
{
    public const string Prefix = CatalogIds.PlaylistPrefix + "spotify-";

    public static string Format(int id) => $"{Prefix}{id.ToString(System.Globalization.CultureInfo.InvariantCulture)}";

    public static int? Parse(string? id) =>
        id != null && id.StartsWith(Prefix, StringComparison.Ordinal)
                   && int.TryParse(id.AsSpan(Prefix.Length), System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var v)
            ? v
            : null;

    /// <summary>The library songs of a Spotify playlist in Spotify's order; tracks not in the library are left out.</summary>
    public static List<CatalogSong> Songs(Data.SpotifyPlaylist playlist, CatalogSnapshot catalog)
    {
        var matcher = SpotifyMatcher.For(catalog);
        return playlist.Tracks.OrderBy(t => t.Position).Select(matcher.Match).OfType<CatalogSong>().ToList();
    }
}

