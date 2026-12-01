using MusicManager.Core.Catalog;
using MusicManager.Core.Data;

namespace MusicManager.Web.AppApi;

// Objects of the app API (/api/v1). camelCase JSON, null fields are left out. IDs are the same as in the Subsonic API,
// so favorites, plays and playlists are shared with Symfonium.

public sealed record ArtistRefDto(string Id, string Name);

public sealed record ReplayGainDto(double? TrackGain, double? TrackPeak);

public sealed record SongDto
{
    public required string Id { get; init; }
    public required string Title { get; init; }
    public required string Artist { get; init; }
    public required List<ArtistRefDto> Artists { get; init; }
    public required string AlbumId { get; init; }
    public required string Album { get; init; }
    public required string AlbumArtist { get; init; }
    public int? Track { get; init; }
    public int? Disc { get; init; }
    public int? Year { get; init; }
    public List<string> Genres { get; init; } = [];

    /// <summary>Length in seconds.</summary>
    public int Duration { get; init; }

    public int? BitRate { get; init; }
    public required string Suffix { get; init; }
    public long Size { get; init; }
    public string? CoverId { get; init; }
    public ReplayGainDto? ReplayGain { get; init; }
    public bool Starred { get; init; }

    /// <summary>The song has an open report ("Meldungen").</summary>
    public bool Reported { get; init; }

    public int PlayCount { get; init; }
}

public sealed record AlbumDto
{
    public required string Id { get; init; }
    public required string Name { get; init; }
    public required string Artist { get; init; }
    public string? ArtistId { get; init; }
    public int? Year { get; init; }
    public int SongCount { get; init; }
    public int Duration { get; init; }
    public string? CoverId { get; init; }
    public bool Starred { get; init; }
    public List<SongDto>? Songs { get; init; }
}

public sealed record ArtistDto
{
    public required string Id { get; init; }
    public required string Name { get; init; }
    public int AlbumCount { get; init; }
    public string? CoverId { get; init; }
    public bool Starred { get; init; }

    /// <summary>Its albums (only in the single artist); for an artist without own albums the ones it appears on.</summary>
    public List<AlbumDto>? Albums { get; init; }
}

/// <summary>Kind of playlist: Music Manager's own (<c>smart</c>), a kept Spotify playlist, or one made in a client.</summary>
public static class PlaylistKinds
{
    public const string Smart = "smart";
    public const string Spotify = "spotify";
    public const string User = "user";
}

public sealed record PlaylistDto
{
    public required string Id { get; init; }
    public required string Name { get; init; }
    public string? Comment { get; init; }
    public required string Kind { get; init; }
    public bool Readonly { get; init; }
    public int SongCount { get; init; }
    public int Duration { get; init; }
    public string? CoverId { get; init; }
    public List<SongDto>? Songs { get; init; }
}

public sealed record SearchResultDto(List<ArtistDto> Artists, List<AlbumDto> Albums, List<SongDto> Songs);

/// <summary>The app version the server brings along (built from the same commit as the server).</summary>
/// <summary>What changed in the app, newest first: the app shows the entries newer than itself.</summary>
public sealed record AppChangeDto(int VersionCode, string Text);

public sealed record AppReleaseDto(int VersionCode, string VersionName, long Size, IReadOnlyList<AppChangeDto>? Changes = null);

/// <param name="ServerVersion">The commit the server was built from, as in the web app's bar ("sha-4d54262 · 30.11.2026 18:05"), or "dev".</param>
public sealed record InfoDto(int ApiVersion, string ServerVersion, AppReleaseDto? App);

public sealed record ReportRequest(string? Note);

public sealed record ReportDto(int Id, string SongId, int Count, string? Note);

/// <summary>A start ("started", now playing) or a finished play ("played") of a song.</summary>
public sealed record PlayRequest(string SongId, string Event, long? At);

public sealed record ErrorDto(string Error);

/// <summary>Maps catalog items with the user's data (favorites, plays) and the songs that have an open report.</summary>
public sealed class AppMapper(UserDataSnapshot user, IReadOnlySet<string> reported)
{
    private static List<ArtistRefDto> Refs(IEnumerable<ArtistRef> artists) => artists.Select(a => new ArtistRefDto(a.Id, a.Name)).ToList();

    public SongDto Song(CatalogSong s) => new()
    {
        Id = s.Id,
        Title = s.Title,
        Artist = s.DisplayArtist ?? CatalogSnapshot.UnknownArtist,
        Artists = Refs(s.Artists),
        AlbumId = s.Album.Id,
        Album = s.Album.Name,
        AlbumArtist = s.DisplayAlbumArtist ?? CatalogSnapshot.UnknownArtist,
        Track = s.TrackNumber,
        Disc = s.DiscNumber,
        Year = s.Year,
        Genres = s.Genres,
        Duration = s.Duration,
        BitRate = s.BitrateKbps,
        Suffix = s.Suffix,
        Size = s.Size,
        CoverId = s.CoverArt,
        ReplayGain = s.ReplayGain is { } rg ? new ReplayGainDto(rg.TrackGain, rg.TrackPeak) : null,
        Starred = user.Starred(s.Id) != null,
        Reported = reported.Contains(s.Id),
        PlayCount = user.Plays(s.Id).Count,
    };

    public AlbumDto Album(CatalogAlbum a, bool withSongs = false) => new()
    {
        Id = a.Id,
        Name = a.Name,
        Artist = a.DisplayArtist ?? CatalogSnapshot.UnknownArtist,
        ArtistId = a.ArtistId,
        Year = a.Year,
        SongCount = a.Songs.Count,
        Duration = a.Duration,
        CoverId = a.CoverArt,
        Starred = user.Starred(a.Id) != null,
        Songs = withSongs ? a.Songs.Select(Song).ToList() : null,
    };

    public ArtistDto Artist(CatalogArtist a, IReadOnlyList<CatalogAlbum>? albums = null) => new()
    {
        Id = a.Id,
        Name = a.Name,
        AlbumCount = albums?.Count ?? a.Albums.Count,
        CoverId = a.Id,
        Starred = user.Starred(a.Id) != null,
        Albums = albums?.Select(x => Album(x)).ToList(),
    };

    public PlaylistDto Smart(SmartPlaylist p, IReadOnlyList<CatalogSong> songs, bool withSongs) => new()
    {
        Id = p.Id, Name = p.Name, Comment = p.Comment, Kind = PlaylistKinds.Smart, Readonly = true, SongCount = songs.Count,
        Duration = songs.Sum(s => s.Duration), CoverId = p.Id, Songs = withSongs ? songs.Select(Song).ToList() : null,
    };

    public PlaylistDto Spotify(SpotifyPlaylist p, IReadOnlyList<CatalogSong> songs, bool withSongs) => new()
    {
        Id = SpotifyPlaylistIds.Format(p.Id), Name = p.Name,
        Comment = $"Spotify-Playlist{(p.OwnerName is { Length: > 0 } o ? $" · von {o}" : "")} · {songs.Count} von {p.Tracks.Count} Titeln vorhanden",
        Kind = PlaylistKinds.Spotify, Readonly = true, SongCount = songs.Count, Duration = songs.Sum(s => s.Duration),
        CoverId = SpotifyPlaylistIds.Format(p.Id), Songs = withSongs ? songs.Select(Song).ToList() : null,
    };

    /// <summary>A playlist made in a client; only entries whose song is in the library are shown and counted.</summary>
    public PlaylistDto User(Playlist p, CatalogSnapshot catalog, bool withSongs)
    {
        var songs = p.Entries.Select(e => catalog.Song(e.SongId)).OfType<CatalogSong>().ToList();
        return new PlaylistDto
        {
            Id = CatalogIds.Playlist(p.Id), Name = p.Name, Comment = p.Comment, Kind = PlaylistKinds.User, SongCount = songs.Count,
            Duration = songs.Sum(s => s.Duration), CoverId = songs.Select(s => s.CoverArt).FirstOrDefault(c => c != null),
            Songs = withSongs ? songs.Select(Song).ToList() : null,
        };
    }
}
