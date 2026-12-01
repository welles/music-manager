using MusicManager.Core.Catalog;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Services;
using MusicManager.Web.Subsonic;

namespace MusicManager.Web.Media;

/// <summary>What a client asks for when it streams a song.</summary>
/// <param name="Format">Target format (<c>mp3</c>, <c>opus</c>, <c>aac</c>; <c>raw</c> = always the original), or none.</param>
/// <param name="MaxBitRate">Upper bitrate in kbit/s, or none.</param>
/// <param name="TimeOffset">Start in seconds (a jump into the song), or none.</param>
/// <param name="EstimateLength">Announce an estimated length for a transcoded stream (some players need one).</param>
/// <param name="Download">Always the original, as an attachment.</param>
/// <param name="Client">Name of the client, for the log.</param>
public sealed record StreamRequest(
    string? Format = null,
    int? MaxBitRate = null,
    int? TimeOffset = null,
    bool EstimateLength = false,
    bool Download = false,
    string? Client = null);

/// <summary>
/// Streams, downloads and covers of the library, shared by the OpenSubsonic API (<c>/rest</c>) and the app API
/// (<c>/api/v1</c>): one way to transcode, cache and log, whichever API asks.
/// </summary>
public static class SongMedia
{
    /// <summary>
    /// The original file (with ranges), or transcoded on the fly when the client asks for a lower bitrate or another
    /// format; a download always gets the original. Null when the song's file is missing.
    /// </summary>
    public static IResult? Serve(HttpContext http, CatalogSong song, StreamRequest request)
    {
        var services = http.RequestServices;
        var path = services.GetRequiredService<Storage>().LibraryPath(song.RelativePath);
        if (!File.Exists(path)) return null;
        var raw = string.Equals(request.Format?.Trim(), "raw", StringComparison.OrdinalIgnoreCase);
        // A jump into the song (timeOffset) needs a stream from that point even when the client wants the original.
        var plan = Transcoding.Decide(song.Suffix, song.BitrateKbps, request.Format, request.MaxBitRate)
                   ?? (request.TimeOffset is > 0 && !raw ? Transcoding.ForOffset(song.Suffix, song.BitrateKbps) : null);
        if (!request.Download && plan != null)
        {
            // Parameters first: one that fails must not leave a started ffmpeg behind without a reader.
            // A duration of 0 means unknown (unreadable file): then the offset is not limited.
            var offset = Math.Max(0, request.TimeOffset ?? 0);
            if (song.Duration > 0) offset = Math.Min(offset, song.Duration - 1);
            var mode = $"{plan.Format.Name} {plan.Kbps}k{(offset > 0 ? $" from {offset} s" : "")}";

            // Encoded before: the finished file, with its length and ranges.
            if (offset == 0 && services.GetRequiredService<TranscodeCache>().Find(path, plan) is { } cached)
            {
                StreamMeter.Attach(http, song, $"{mode} cached", request.Client);
                return Results.File(cached, plan.Format.ContentType, enableRangeProcessing: true);
            }

            if (Transcoded(http, path, song, plan, offset, request.EstimateLength) is { } transcoded)
            {
                StreamMeter.Attach(http, song, mode, request.Client);
                return transcoded;
            }
        }

        StreamMeter.Attach(http, song, request.Download ? "download" : $"original {song.Suffix}{(song.BitrateKbps is { } k ? $" {k}k" : "")}",
            request.Client);
        return Results.File(path, SubsonicMapper.ContentType(path), request.Download ? Path.GetFileName(path) : null, enableRangeProcessing: true);
    }

    /// <summary>
    /// The song encoded while it is sent. No ranges (the size is not known in advance); a jump into the song comes as
    /// an offset in seconds. With <paramref name="estimate"/> the response announces an estimated size and is padded
    /// or cut to exactly that, as some players need a length.
    /// </summary>
    /// <remarks>
    /// Null when ffmpeg cannot be started: then the original is served, music rather than an error. A whole song (no
    /// offset) is written to the <see cref="TranscodeCache"/> while it is sent and kept there if it ran through.
    /// </remarks>
    private static IResult? Transcoded(HttpContext http, string path, CatalogSong song, TranscodePlan plan, int offset, bool estimate)
    {
        var services = http.RequestServices;
        // Without a known duration no length is announced: an estimate from nothing would cut the song after a second.
        long? length = estimate && song.Duration > 0 ? Transcoding.EstimateBytes(plan, song.Duration, offset) : null;

        // HEAD only wants the headers: no need to encode the whole song for a body nobody receives.
        if (HttpMethods.IsHead(http.Request.Method))
        {
            SetTranscodedHeaders(http, length);
            return Results.Stream(_ => Task.CompletedTask, plan.Format.ContentType);
        }

        var audio = services.GetRequiredService<AudioTools>();
        if (audio.StartTranscode(path, plan, offset) is not { } ffmpeg) return null;

        var entry = offset == 0 ? services.GetRequiredService<TranscodeCache>().Begin(path, plan) : null;
        SetTranscodedHeaders(http, length);
        var aborted = http.RequestAborted;
        return Results.Stream(async output =>
        {
            await using var _ = entry;
            var exact = length != null ? new ExactLengthStream(output, length.Value) : null;
            Stream target = exact ?? output;
            if (entry == null)
            {
                // Nothing to keep: when the client goes away (skip), ffmpeg is stopped right there.
                await audio.PumpAsync(ffmpeg, path, target, aborted);
                if (exact != null) await exact.PadAsync(aborted);
                return;
            }

            // Into the cache as well: the encode runs to the end even when the client goes away early (a skip, a
            // cancelled pre-cache), so the next request finds the whole song. Only a server shutdown stops it.
            // The cache gets ffmpeg's output as it is, before an estimated length pads or cuts what the client gets.
            var tee = new CacheTeeStream(entry.Stream, target, aborted, services.GetRequiredService<ILoggerFactory>().CreateLogger<CacheTeeStream>());
            var complete = await audio.PumpAsync(ffmpeg, path, tee, services.GetRequiredService<IHostApplicationLifetime>().ApplicationStopping);
            // Into the cache first: padding goes to the client only, and its going away then must not cost the entry.
            if (complete && !tee.CacheFailed) await entry.CommitAsync();
            if (exact != null && !tee.ClientGone) await exact.PadAsync(aborted);
        }, plan.Format.ContentType);
    }

    private static void SetTranscodedHeaders(HttpContext http, long? length)
    {
        http.Response.Headers.AcceptRanges = "none";
        if (length != null) http.Response.ContentLength = length;
    }

    /// <summary>
    /// Cover of a song, album, artist or playlist (Music Manager's own and Spotify playlists have fixed pictures),
    /// scaled to <paramref name="size"/> pixels if given. Null when there is none.
    /// </summary>
    public static async Task<IResult?> CoverAsync(HttpContext http, CatalogSnapshot catalog, string id, int? size)
    {
        var services = http.RequestServices;
        var ct = http.RequestAborted;
        var normalized = ThumbnailCache.Normalize(size);
        var storage = services.GetRequiredService<Storage>();

        // The source: an image file, or a song file with an embedded cover (also the key of the scaled copies).
        string? source = null;
        var embedded = false;
        if (SmartPlaylists.Find(id) is { } smart)
        {
            // Fixed pictures shipped with the app (sources in docs/playlist-covers), not the cover of a changing first song.
            source = Path.Combine(services.GetRequiredService<IWebHostEnvironment>().WebRootPath, "playlist-covers",
                $"{smart.Id[SmartPlaylists.Prefix.Length..]}.png");
        }
        else if (SpotifyPlaylistIds.Parse(id) is { } spotifyId)
        {
            // The playlist's own picture from Spotify with a Spotify badge; without one, a generic Spotify cover.
            source = await SpotifyCovers.PathAsync(services, spotifyId, ct);
        }
        else if (id.StartsWith(CatalogIds.ArtistPrefix, StringComparison.Ordinal) && catalog.Artist(id) is { } artist)
        {
            (source, var pending) = await services.GetRequiredService<ArtistImageService>().LookupAsync(artist.Name, artist.MbArtistId, ct);
            // Still being looked up: the app asks again soon instead of waiting as for an artist without a picture.
            if (pending) http.Response.Headers["X-Artist-Image"] = "pending";
        }
        else
        {
            var song = id.StartsWith(CatalogIds.SongPrefix, StringComparison.Ordinal) ? catalog.Song(id) : null;
            var album = song?.Album ?? catalog.Album(id);
            song ??= album?.CoverSong;
            if (song is { HasCover: false }) song = song.Album.CoverSong;

            // A cover file in the album's own folder (usually larger) goes before the embedded cover.
            if (album?.Folder is { } folder && AlbumCoverService.Find(storage.LibraryPath(folder)) is { } coverFile)
                source = coverFile;
            else if (song != null)
            {
                source = storage.LibraryPath(song.RelativePath);
                embedded = true;
            }
        }

        if (source == null || !File.Exists(source)) return null;
        var file = source;
        async Task<byte[]?> Load() =>
            !File.Exists(file) ? null : embedded ? TagIo.ReadEmbeddedCover(file) : await File.ReadAllBytesAsync(file);

        if (normalized != null && await services.GetRequiredService<ThumbnailCache>().GetAsync(source, normalized.Value, Load, ct) is { } thumbnail)
        {
            http.Response.Headers.CacheControl = "private, max-age=3600";
            return Results.File(thumbnail, "image/jpeg");
        }

        // The original, also when it could not be scaled.
        if (await Load() is not { } original) return null;
        http.Response.Headers.CacheControl = "private, max-age=3600";
        return Results.File(original, ImageType(original));
    }

    private static string ImageType(byte[] data) => data.Length > 3 && data[0] == 0x89 && data[1] == 0x50 ? "image/png" : "image/jpeg";

    /// <summary>Passes on at most <c>length</c> bytes and fills up to it with zeros at the end (players skip those).</summary>
    private sealed class ExactLengthStream(Stream inner, long length) : Stream
    {
        private long _written;

        public override async ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken ct = default)
        {
            var take = (int)Math.Min(buffer.Length, length - _written);
            if (take <= 0) return;
            await inner.WriteAsync(buffer[..take], ct);
            _written += take;
        }

        public async Task PadAsync(CancellationToken ct)
        {
            var zeros = new byte[16 * 1024];
            while (_written < length)
            {
                var n = (int)Math.Min(zeros.Length, length - _written);
                await inner.WriteAsync(zeros.AsMemory(0, n), ct);
                _written += n;
            }
        }

        public override Task WriteAsync(byte[] buffer, int offset, int count, CancellationToken ct) =>
            WriteAsync(buffer.AsMemory(offset, count), ct).AsTask();

        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        public override void Flush() => inner.Flush();
        public override Task FlushAsync(CancellationToken ct) => inner.FlushAsync(ct);
        public override int Read(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override bool CanRead => false;
        public override bool CanSeek => false;
        public override bool CanWrite => true;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => _written; set => throw new NotSupportedException(); }
    }
}
