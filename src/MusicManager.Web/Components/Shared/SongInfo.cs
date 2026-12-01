using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;

namespace MusicManager.Web.Components.Shared;

/// <summary>
/// What <see cref="SongCard"/> shows for one song, whatever it comes from: a file's tags, a library track,
/// a MusicBrainz candidate or a Spotify/Deezer match. Every place that shows a song builds one of these.
/// </summary>
public sealed record SongInfo
{
    public string? Title { get; init; }
    public string? Artist { get; init; }

    /// <summary>Individual artists; with <see cref="LinkArtists"/> each one links to its library page.</summary>
    public IReadOnlyList<string> Artists { get; init; } = [];

    /// <summary>MusicBrainz IDs at the positions of <see cref="Artists"/> (null where unknown), for their pictures.</summary>
    public IReadOnlyList<string?> ArtistMbIds { get; init; } = [];

    public string? ArtistMbId(int index) => index < ArtistMbIds.Count ? ArtistMbIds[index] : null;

    public bool LinkArtists { get; init; }

    public string? Album { get; init; }

    /// <summary>Link of the album (library page or the release in the source).</summary>
    public string? AlbumHref { get; init; }

    public bool AlbumHrefExternal { get; init; }

    /// <summary>Shown only when it differs from the artist.</summary>
    public string? AlbumArtist { get; init; }

    public string? Date { get; init; }
    public string? Country { get; init; }

    /// <summary>Release type, e.g. "Album + Compilation · Official · CD".</summary>
    public string? Type { get; init; }

    public string? Track { get; init; }
    public string? Duration { get; init; }
    public string? Label { get; init; }
    public IReadOnlyList<string> Genres { get; init; } = [];
    public string? Isrc { get; init; }

    /// <summary>Codec and bitrate of the file.</summary>
    public string? Format { get; init; }

    public string? Path { get; init; }

    public string? CoverUrl { get; init; }

    /// <summary>Tried in order when the cover (or the previous fallback) cannot be loaded.</summary>
    public IReadOnlyList<string> CoverFallbacks { get; init; } = [];

    /// <summary>Additional labelled fields of one place (e.g. how a candidate was recognised).</summary>
    public IReadOnlyList<(string Label, string Value)> Extra { get; init; } = [];

    /// <summary>
    /// The small round picture next to an artist's name. Without a picture the request fails (no placeholder) and the
    /// page drops the image (<c>onerror</c>); with the MusicBrainz ID the lookup finds the right artist.
    /// </summary>
    public static string ArtistImage(string name, string? mbArtistId = null) =>
        $"api/artists/image?name={Uri.EscapeDataString(name)}{(mbArtistId == null ? "" : $"&mbid={mbArtistId}")}&size=64&placeholder=false";

    /// <summary>The MusicBrainz ID inside a catalog artist ID ("ar-&lt;mbid&gt;"), if it has one.</summary>
    private static string? MbIdOf(string artistId) =>
        artistId.StartsWith(Core.Catalog.CatalogIds.ArtistPrefix, StringComparison.Ordinal) && Guid.TryParse(artistId[Core.Catalog.CatalogIds.ArtistPrefix.Length..], out _)
            ? artistId[Core.Catalog.CatalogIds.ArtistPrefix.Length..]
            : null;

    /// <summary>MusicBrainz IDs of a library track's artists, when the lists line up.</summary>
    private static IReadOnlyList<string?> MbIds(LibraryTrack t) =>
        t.Artists.Count > 0 && t.MbArtistIds.Count == t.Artists.Count ? t.MbArtistIds.Select(id => Guid.TryParse(id, out _) ? id : null).ToList() : [];

    public string? ArtistLine => Artists.Count > 0 ? string.Join(Core.Catalog.ArtistLine.Separator, Artists) : Artist;

    public static string? FormatLength(double? seconds) =>
        seconds is > 0 and var s ? TimeSpan.FromSeconds(s).ToString(s >= 3600 ? @"h\:mm\:ss" : @"m\:ss") : null;

    public static string? FormatTrack(int? number, int? count) =>
        number == null ? null : count is > 0 ? $"{number}/{count}" : number.ToString();

    public static string? FormatAudio(string? codec, int? bitrateKbps) =>
        Join(" · ", codec, bitrateKbps != null ? $"{bitrateKbps} kbps" : null);

    private static string? Join(string separator, params string?[] parts)
    {
        var text = string.Join(separator, parts.Where(p => !string.IsNullOrWhiteSpace(p)));
        return text.Length == 0 ? null : text;
    }

    private static string? ReleaseUrl(string? mbReleaseId) =>
        mbReleaseId == null ? null : $"https://musicbrainz.org/release/{mbReleaseId}";

    public static SongInfo From(TagSet? t) => t == null ? new SongInfo() : new SongInfo
    {
        Title = t.Title,
        Artist = t.Artist,
        Artists = t.Artists,
        Album = t.Album,
        AlbumHref = ReleaseUrl(t.MbReleaseId),
        AlbumHrefExternal = true,
        AlbumArtist = t.AlbumArtist,
        Date = t.Date,
        Country = t.ReleaseCountry,
        Type = Join(" · ", t.ReleaseType, t.ReleaseStatus),
        Track = FormatTrack(t.TrackNumber, t.TrackCount),
        Label = t.Label,
        Genres = t.Genres,
        Isrc = t.Isrc,
    };

    /// <summary>Cover of a library song, scaled down for the song lists (see <see cref="ThumbnailCache.SongSize"/>).</summary>
    public static string LibraryCover(int entryId) => $"api/library/{entryId}/cover?size={ThumbnailCache.SongSize}";

    public static SongInfo From(LibraryTrack t) => new()
    {
        Title = t.Title ?? System.IO.Path.GetFileName(t.RelativePath),
        Artist = t.Artist,
        Artists = t.ArtistNames,
        ArtistMbIds = MbIds(t),
        LinkArtists = true,
        Album = t.Album,
        AlbumHref = t.Album == null ? null : TrackGrid.AlbumHref(t),
        AlbumArtist = Core.Catalog.ArtistLine.Format(t.AlbumArtist, t.AlbumArtists),
        Date = t.Year?.ToString(),
        Track = FormatTrack(t.TrackNumber, null),
        Duration = FormatLength(t.DurationSeconds),
        Genres = t.Genres,
        Format = FormatAudio(t.Codec, t.BitrateKbps),
        Path = t.RelativePath,
        CoverUrl = LibraryCover(t.Id),
    };

    /// <summary>A song of the Subsonic catalog (statistics, history).</summary>
    public static SongInfo From(Core.Catalog.CatalogSong s) => new()
    {
        Title = s.Title,
        Artist = s.ArtistLine,
        Artists = s.Artists.Select(a => a.Name).ToList(),
        ArtistMbIds = s.Artists.Select(a => MbIdOf(a.Id)).ToList(),
        LinkArtists = true,
        Album = s.Album.Name,
        Duration = FormatLength(s.Duration),
        CoverUrl = $"api/library/{s.EntryId}/cover",
    };

    public static SongInfo From(LibraryEntry e) => new()
    {
        Title = e.Title ?? System.IO.Path.GetFileName(e.RelativePath),
        Artist = Core.Catalog.ArtistLine.Format(e.Artist, e.Artists),
        Album = e.Album,
        AlbumHref = ReleaseUrl(e.MbReleaseId),
        AlbumHrefExternal = true,
        AlbumArtist = Core.Catalog.ArtistLine.Format(e.AlbumArtist, e.AlbumArtists),
        Date = e.Date,
        Duration = FormatLength(e.DurationSeconds),
        Isrc = e.Isrc,
        Format = FormatAudio(e.Codec, e.BitrateKbps),
        Path = e.RelativePath,
        CoverUrl = LibraryCover(e.Id),
    };

    public static SongInfo From(DuplicateMatch m) => new()
    {
        Title = m.Title ?? System.IO.Path.GetFileName(m.RelativePath),
        Artist = m.Artist,
        Album = m.Album,
        AlbumHref = ReleaseUrl(m.MbReleaseId),
        AlbumHrefExternal = true,
        Date = m.Date,
        Duration = FormatLength(m.DurationSeconds),
        Format = FormatAudio(m.Codec, m.BitrateKbps),
        Path = m.RelativePath,
        CoverUrl = LibraryCover(m.LibraryEntryId),
    };

    /// <summary>A MusicBrainz candidate; the cover comes from the Cover Art Archive (release, then release group).</summary>
    public static SongInfo From(ReleaseCandidate c, double? fileSeconds = null)
    {
        var r = c.Release;
        return new SongInfo
        {
            Title = c.RecordingTitle,
            Artist = c.RecordingArtist,
            Album = r.Title,
            AlbumHref = ReleaseUrl(r.ReleaseId),
            AlbumHrefExternal = true,
            AlbumArtist = r.ArtistString,
            Date = r.Date,
            Country = r.Country,
            Type = Join(" · ",
                Join(" + ", [r.PrimaryType, .. r.SecondaryTypes]),
                r.Status,
                Join(", ", [.. r.Formats])),
            Track = FormatTrack(r.TrackPosition, r.TrackCount),
            Duration = WithFileLength(c.RecordingLengthSeconds, fileSeconds),
            CoverUrl = $"https://coverartarchive.org/release/{r.ReleaseId}/front-250",
            CoverFallbacks = r.ReleaseGroupId == null ? [] : [$"https://coverartarchive.org/release-group/{r.ReleaseGroupId}/front-250"],
            Extra = [("Erkennung", $"{MatchSourceName(c.MatchSource)} {c.MatchScore:P0}")],
        };
    }

    public static SongInfo From(ExternalMatch m, double? fileSeconds = null) => new()
    {
        Title = m.Title,
        Artist = string.Join(", ", m.Artists) + (m.FeaturedArtists.Count > 0 ? $" feat. {string.Join(", ", m.FeaturedArtists)}" : ""),
        Album = m.Album,
        AlbumHref = m.Url,
        AlbumHrefExternal = true,
        AlbumArtist = m.AlbumArtists.Count > 0 ? string.Join(", ", m.AlbumArtists) : null,
        Date = m.ReleaseDate,
        Type = m.AlbumType,
        Track = FormatTrack(m.TrackNumber, m.TrackCount),
        Duration = WithFileLength(m.DurationSeconds, fileSeconds),
        Label = m.Label,
        Genres = m.Genres,
        Isrc = m.Isrc,
        CoverUrl = m.CoverUrl,
    };

    /// <summary>"1:37 (Datei 1:39)": the length in the source next to the length of the file it is compared with.</summary>
    private static string? WithFileLength(double? seconds, double? fileSeconds)
    {
        var length = FormatLength(seconds);
        var file = FormatLength(fileSeconds);
        return file == null ? length : $"{length ?? "–"} (Datei {file})";
    }

    private static string MatchSourceName(string source) => source switch
    {
        "acoustid" => "AcoustID",
        "search" => "Textsuche",
        "manual" => "manuell",
        _ => source,
    };
}
