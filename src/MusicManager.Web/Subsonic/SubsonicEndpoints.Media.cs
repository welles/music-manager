using MusicManager.Web.Media;

namespace MusicManager.Web.Subsonic;

// Media: stream, download and cover art (album folder cover, embedded cover, artist image); the work is done by SongMedia.
public static partial class SubsonicEndpoints
{
    private static void MapMedia()
    {
        // The original file (with ranges), or transcoded on the fly when the client asks for a lower bitrate or
        // another format (maxBitRate, format, timeOffset, estimateContentLength); download always gets the original.
        Add("stream", r => ServeSongAsync(r, download: false));
        Add("download", r => ServeSongAsync(r, download: true));
        Add("getCoverArt", GetCoverArtAsync);
    }

    private static async Task<IResult> ServeSongAsync(SubsonicRequest r, bool download)
    {
        var catalog = await Catalog(r);
        var song = catalog.Song(r.Require("id")) ?? throw SubsonicException.NotFound("Song");
        var request = new StreamRequest(r.Get("format"), r.GetInt("maxBitRate"), r.GetInt("timeOffset"), r.GetBool("estimateContentLength") == true,
            download, r.Get("c"));
        return SongMedia.Serve(r.Http, song, request) ?? throw SubsonicException.NotFound("File");
    }

    private static async Task<IResult> GetCoverArtAsync(SubsonicRequest r)
    {
        var id = r.Require("id");
        var size = r.GetInt("size");
        return await SongMedia.CoverAsync(r.Http, await Catalog(r), id, size) ?? throw SubsonicException.NotFound("Cover art");
    }
}
