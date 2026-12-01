using System.Text.Json;
using System.Threading.Channels;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using MusicManager.Core.Catalog;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Core.Pipeline;

/// <summary>
/// Artist images: Wikidata (exact, via the MusicBrainz artist), then Deezer, then Spotify (exact name
/// match only). Images are fetched in the background and cached in the data folder, from where the web app
/// and the Subsonic API serve them. Artists asked for go first; the library's other artists are looked up
/// beforehand when nothing is asked for, so their pictures are there when they are first shown.
/// </summary>
public sealed class ArtistImageService(
    IDbContextFactory<AppDbContext> dbFactory,
    SettingsService settingsService,
    MusicBrainzService musicBrainz,
    DeezerClient deezer,
    SpotifyClient spotify,
    CoverArtService downloader,
    AudioTools audio,
    Storage storage,
    IOptions<MusicManagerOptions> options,
    IHttpClientFactory httpFactory,
    MediaCatalog catalog,
    ILogger<ArtistImageService> logger) : BackgroundService
{
    /// <summary>Artists without an image are looked up again after this time.</summary>
    private static readonly TimeSpan RetryNotFound = TimeSpan.FromDays(30);

    /// <summary>
    /// The library's artists are checked for missing pictures this often (new artists come with new songs, the setting
    /// may be switched on); a cheap query when nothing is missing.
    /// </summary>
    private static readonly TimeSpan PrefetchEvery = TimeSpan.FromHours(1);

    /// <summary>Pause between prefetched lookups.</summary>
    private static readonly TimeSpan PrefetchGap = TimeSpan.FromMilliseconds(500);

    /// <summary>After this many prefetched lookups failed in a row, the prefetch pauses for <see cref="PrefetchPause"/>.</summary>
    private const int PrefetchMaxFailures = 3;

    private static readonly TimeSpan PrefetchPause = TimeSpan.FromMinutes(30);

    private int _prefetchFailures;
    private DateTimeOffset _prefetchPausedUntil;

    /// <summary>Artists asked for (a page, the app): before <see cref="_prefetch"/>.</summary>
    private readonly Channel<(string Name, string? MbId)> _queue = Channel.CreateUnbounded<(string, string?)>();

    /// <summary>The library's artists without a lookup yet: only when nobody waits for one.</summary>
    private readonly Channel<(string Name, string? MbId)> _prefetch = Channel.CreateUnbounded<(string, string?)>();

    /// <summary>Artists waiting or being looked up; the value is whether one waits in <see cref="_queue"/>.</summary>
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, bool> _queued = new();

    private string DataRoot => Path.GetFullPath(options.Value.DataPath);
    private string ImageDir => Path.Combine(DataRoot, "artists");

    public static string KeyOf(string name) => TextUtil.Normalize(name);

    /// <summary>After a lookup failed (a source down), it is not queued again before this.</summary>
    private static readonly TimeSpan RetryFailed = TimeSpan.FromMinutes(10);

    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, DateTimeOffset> _failedAt = new();

    /// <summary>Path of the cached image, or null (then a lookup is queued).</summary>
    public async Task<string?> GetImagePathAsync(string name, string? mbArtistId, CancellationToken ct) =>
        (await LookupAsync(name, mbArtistId, ct)).Path;

    /// <summary>
    /// The cached image; without one a lookup is queued (unless artist images are off, or the last attempt failed
    /// just now), and <see cref="ArtistImageLookup.Pending"/> says whether one is waiting or running: then the picture
    /// may come in a moment.
    /// </summary>
    public async Task<ArtistImageLookup> LookupAsync(string name, string? mbArtistId, CancellationToken ct)
    {
        var key = KeyOf(name);
        if (key.Length == 0) return new(null, false);
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var entry = await db.ArtistImages.AsNoTracking().FirstOrDefaultAsync(a => a.Key == key, ct);
        if (entry?.FilePath != null && File.Exists(Path.Combine(DataRoot, entry.FilePath)))
            return new(Path.Combine(DataRoot, entry.FilePath), false);

        if ((entry == null || entry.FetchedAt < DateTimeOffset.UtcNow - RetryNotFound)
            && !(_failedAt.TryGetValue(key, out var failed) && failed > DateTimeOffset.UtcNow - RetryFailed)
            && (await settingsService.GetAsync(ct)).ArtistImagesEnabled)
            Enqueue(name, mbArtistId);
        return new(null, _queued.ContainsKey(key));
    }

    public void Enqueue(string name, string? mbArtistId)
    {
        var key = KeyOf(name);
        // Waiting among the prefetched ones: asked for now, so it moves to the front (the later copy is skipped).
        if (_queued.TryAdd(key, true) || _queued.TryUpdate(key, true, false))
            _queue.Writer.TryWrite((name, mbArtistId));
    }

    /// <summary>Queues the library's artists that were never looked up (or not for a long time), behind those asked for.</summary>
    private async Task PrefetchAsync(CancellationToken ct)
    {
        if (!(await settingsService.GetAsync(ct)).ArtistImagesEnabled) return;
        var snapshot = await catalog.GetAsync(ct);
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var cutoff = DateTimeOffset.UtcNow - RetryNotFound;
        var known = (await db.ArtistImages.AsNoTracking().Select(a => new { a.Key, a.FilePath, a.FetchedAt }).ToListAsync(ct))
            .Where(a => a.FilePath != null || a.FetchedAt >= cutoff)
            .Select(a => a.Key)
            .ToHashSet();
        var queued = 0;
        foreach (var artist in snapshot.Artists)
        {
            var key = KeyOf(artist.Name);
            if (key.Length == 0 || known.Contains(key) || (_failedAt.TryGetValue(key, out var failed) && failed > DateTimeOffset.UtcNow - RetryFailed)
                || !_queued.TryAdd(key, false))
                continue;
            _prefetch.Writer.TryWrite((artist.Name, artist.MbArtistId));
            queued++;
        }

        if (queued > 0) logger.LogInformation("Artist images: {Count} artists queued for looking up", queued);
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        _ = Task.Run(async () =>
        {
            // Not during the start, then now and then (also after the library grew).
            await Task.Delay(TimeSpan.FromMinutes(1), stoppingToken);
            while (!stoppingToken.IsCancellationRequested)
            {
                var wait = PrefetchEvery;
                try
                {
                    await PrefetchAsync(stoppingToken);
                }
                catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
                {
                    logger.LogWarning(ex, "Queueing the library's artists for pictures failed");
                    wait = RetryFailed;
                }

                await Task.Delay(wait, stoppingToken);
            }
        }, stoppingToken);

        while (!stoppingToken.IsCancellationRequested)
        {
            (string Name, string? MbId) item;
            var prefetched = false;
            // Read once: two clock reads could give a negative delay at the end of a pause.
            var pause = _prefetchPausedUntil - DateTimeOffset.UtcNow;
            var paused = pause > TimeSpan.Zero;
            if (!_queue.Reader.TryRead(out item))
            {
                if (paused || !_prefetch.Reader.TryRead(out item))
                {
                    // Waits for either; the other wait is called off, so no waiters pile up.
                    using var wake = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
                    await Task.WhenAny(
                        _queue.Reader.WaitToReadAsync(wake.Token).AsTask(),
                        paused ? Task.Delay(pause, wake.Token) : _prefetch.Reader.WaitToReadAsync(wake.Token).AsTask());
                    wake.Cancel();
                    stoppingToken.ThrowIfCancellationRequested();
                    continue;
                }

                prefetched = true;
            }

            var (name, mbId) = item;
            // Already looked up (an artist moved to the front leaves its prefetch copy behind).
            if (!_queued.ContainsKey(KeyOf(name))) continue;
            try
            {
                if ((await settingsService.GetAsync(stoppingToken)).ArtistImagesEnabled)
                    await FetchAsync(name, mbId, stoppingToken);
                if (prefetched)
                {
                    _prefetchFailures = 0;
                    // Gently: the sources have quotas, and the import shares MusicBrainz.
                    await Task.Delay(PrefetchGap, stoppingToken);
                }
            }
            catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
            {
                logger.LogWarning(ex, "Artist image for {Artist} failed", name);
                _failedAt[KeyOf(name)] = DateTimeOffset.UtcNow;
                // A source down (MusicBrainz busy, a quota): the prefetch waits instead of failing artist after artist.
                if (prefetched && ++_prefetchFailures >= PrefetchMaxFailures)
                {
                    _prefetchFailures = 0;
                    _prefetchPausedUntil = DateTimeOffset.UtcNow + PrefetchPause;
                    logger.LogInformation("Artist images: prefetching paused for {Minutes} min after repeated failures", (int)PrefetchPause.TotalMinutes);
                }
            }
            finally
            {
                _queued.TryRemove(KeyOf(name), out _);
            }
        }
    }

    private async Task FetchAsync(string name, string? mbId, CancellationToken ct)
    {
        string? url = null, source = null;

        if (Guid.TryParse(mbId, out _))
        {
            var qid = await musicBrainz.GetWikidataIdAsync(mbId!, ct);
            if (qid.Length > 0 && await WikidataImageAsync(qid, ct) is { } wiki)
                (url, source) = (wiki, "wikidata");
        }

        if (url == null && await deezer.FindArtistImageAsync(name, ct) is { } dz)
            (url, source) = (dz, "deezer");
        if (url == null && await spotify.FindArtistImageAsync(name, ct) is { } sp)
            (url, source) = (sp, "spotify");

        string? relative = null;
        if (url != null && await downloader.DownloadAsync(url, source!, ct) is { } image
            && await audio.ResizeImageAsync(image.Data, 600, ct) is { } jpeg)
        {
            Directory.CreateDirectory(ImageDir);
            relative = Path.Combine("artists", $"{Convert.ToHexString(System.Security.Cryptography.SHA1.HashData(System.Text.Encoding.UTF8.GetBytes(KeyOf(name))))[..16]}.jpg");
            await File.WriteAllBytesAsync(Path.Combine(DataRoot, relative), jpeg, ct);
        }

        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var key = KeyOf(name);
        var entry = await db.ArtistImages.FirstOrDefaultAsync(a => a.Key == key, ct);
        if (entry == null)
        {
            entry = new ArtistImage { Key = key, Name = name };
            db.ArtistImages.Add(entry);
        }

        entry.MbArtistId = mbId ?? entry.MbArtistId;
        entry.Source = source;
        entry.FilePath = relative;
        entry.FetchedAt = DateTimeOffset.UtcNow;
        await db.SaveChangesAsync(ct);
        logger.LogInformation("Artist image for {Artist}: {Source}", name, source ?? "not found");
    }

    /// <summary>Image (P18) of a Wikidata item, as a Commons thumbnail URL.</summary>
    private async Task<string?> WikidataImageAsync(string qid, CancellationToken ct)
    {
        var http = httpFactory.CreateClient("wikimedia");
        using var doc = JsonDocument.Parse(await http.GetStringAsync($"https://www.wikidata.org/wiki/Special:EntityData/{qid}.json", ct));
        if (!doc.RootElement.GetProperty("entities").TryGetProperty(qid, out var entity)
            || !entity.TryGetProperty("claims", out var claims) || !claims.TryGetProperty("P18", out var p18))
            return null;
        var file = p18[0].GetProperty("mainsnak").GetProperty("datavalue").GetProperty("value").GetString();
        return file == null ? null : $"https://commons.wikimedia.org/wiki/Special:FilePath/{Uri.EscapeDataString(file)}?width=800";
    }
}

/// <summary>An artist's cached image (null: none yet), and whether a lookup for it is still to come.</summary>
public sealed record ArtistImageLookup(string? Path, bool Pending);
