using System.Security.Cryptography;
using System.Text;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using MusicManager.Core.Data;
using MusicManager.Core.Services;

namespace MusicManager.Core.Pipeline;

/// <summary>State of the audio analysis of the library.</summary>
/// <param name="Enabled">An analyzer service is configured.</param>
/// <param name="Running">A pass is analyzing songs right now.</param>
/// <param name="Progress">Songs done in the current pass.</param>
/// <param name="Total">Songs the current pass analyzes.</param>
/// <param name="Analyzed">Library songs with an analysis of the current version.</param>
/// <param name="Failed">Library songs the analyzer could not read (tried again with new audio or a new version).</param>
/// <param name="Songs">Library songs.</param>
/// <param name="Error">Why the service cannot be used right now (unreachable); null when it works.</param>
public sealed record AudioAnalysisState(bool Enabled, bool Running, int Progress, int Total, int Analyzed, int Failed, int Songs, string? Error);

/// <summary>
/// Analyzes the library songs in the background with the analyzer service (<see cref="AnalyzerClient"/>): moods, tempo and
/// genres from the audio, stored in <see cref="AudioAnalysis"/>. A pass runs after the start and whenever the library index
/// changed; it analyzes the songs that have no analysis yet, whose audio changed (new fingerprint) or whose analysis is of
/// an older version, newest songs first. Only reads the files.
/// </summary>
public sealed class AudioAnalysisService(
    IDbContextFactory<AppDbContext> dbFactory,
    AnalyzerClient analyzer,
    LibraryIndexer indexer,
    SettingsService settingsService,
    Storage storage,
    PipelineNotifier notifier,
    ILogger<AudioAnalysisService> logger) : BackgroundService
{
    private static readonly TimeSpan Idle = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan Retry = TimeSpan.FromMinutes(5);
    internal static TimeSpan HealthRetryDelay = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan HealthTimeout = TimeSpan.FromSeconds(10);
    private static readonly TimeSpan HealthWait = TimeSpan.FromSeconds(90);
    internal static TimeSpan OrphanGrace = TimeSpan.FromDays(1);

    /// <summary>A song the service fails on this often (while it stays healthy) is left out until a restart or "jetzt prüfen".</summary>
    internal const int MaxServiceFailures = 3;

    /// <summary>This many songs in a row failing in the service means the service is broken, not the songs.</summary>
    internal const int MaxConsecutiveServiceFailures = 5;

    // Failures in the service per song and audio. Only in memory, never stored: a broken service must not mark songs
    // as failed for good; a restart or "Audioanalyse jetzt prüfen" gives every song new attempts.
    private readonly Dictionary<(string SongId, string AudioKey), int> _serviceFailures = new();

    // Songs of a streak that stopped a pass: the next passes take them last, so the other songs get their turn first (a bad
    // album that makes the service fail cannot hold up the library; in an outage every pass stops early anyway).
    private readonly HashSet<(string SongId, string AudioKey)> _demoted = new();

    // Since when analyses of songs not in the library are kept (the library may be away).
    private DateTime? _orphansKeptSince;

    // Index version the analyses of replaced audio were last dropped for while the service was unreachable.
    private long _staleCheckedIndex = -1;
    // When "jetzt prüfen" was asked: songs stored as failed before then are tried again (each once, also if the pass does not
    // get through for other reasons).
    private DateTimeOffset? _retryRequestedAt;
    private volatile bool _clearAttempts;

    private readonly SemaphoreSlim _trigger = new(0, 1);
    private long _version;
    private volatile bool _running;
    private volatile string? _error;
    private int _progress, _total;
    private (int Analyzed, int Failed, int Songs) _counts;

    /// <summary>Increases whenever analyses were stored; <see cref="Catalog.MediaCatalog"/> rebuilds with it.</summary>
    public long Version => Interlocked.Read(ref _version);

    public bool Enabled => analyzer.Enabled;

    public AudioAnalysisState State =>
        new(analyzer.Enabled, _running, _progress, _total, _counts.Analyzed, _counts.Failed, _counts.Songs, _error);

    /// <summary>Starts a pass now instead of waiting for the next change of the library; it tries the failed songs again.</summary>
    public void RunNow()
    {
        _retryRequestedAt = DateTimeOffset.UtcNow;
        _clearAttempts = true;
        try
        {
            if (_trigger.CurrentCount == 0) _trigger.Release();
        }
        catch (SemaphoreFullException)
        {
            // Asked twice at the same moment: one pass is enough.
        }
    }

    /// <summary>
    /// Key of the audio a song's analysis belongs to: a hash of its fingerprint, so new tags or a move keep the analysis
    /// and replaced audio gets a new one. Without a fingerprint (fingerprinting off or failed) size and time of the file
    /// stand in; then every tag write (new size or time) means a new analysis. Null = the fingerprint is still being
    /// computed; wait for it.
    /// </summary>
    public static string? AudioKey(string? fingerprint, bool fingerprintFailed, bool fingerprinting, long size, DateTime modifiedUtc)
    {
        if (fingerprint != null)
            return Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(fingerprint)))[..32];
        if (fingerprinting && !fingerprintFailed) return null;
        return $"file:{size}:{modifiedUtc.Ticks}";
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        if (!analyzer.Enabled) return;
        // Let the app start up and the index settle first.
        await Task.Delay(TimeSpan.FromSeconds(30), stoppingToken);

        long seenIndex = -1;
        var requested = false;
        while (!stoppingToken.IsCancellationRequested)
        {
            var wait = Idle;
            var index = indexer.Version;
            if (index != seenIndex || requested)
            {
                try
                {
                    // Fully done (nothing left, service reachable): the next pass waits for a change of the library.
                    if (await PassAsync(stoppingToken)) seenIndex = index;
                    else
                    {
                        // Not done (also a pass asked for by hand): try again after the wait, even without a change.
                        seenIndex = -1;
                        wait = Retry;
                    }
                }
                catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
                {
                    logger.LogError(ex, "Audio analysis pass failed");
                    seenIndex = -1;
                    wait = Retry;
                }
                finally
                {
                    notifier.Notify();
                }
            }

            try
            {
                requested = await _trigger.WaitAsync(wait, stoppingToken);
            }
            catch (OperationCanceledException)
            {
                return;
            }
        }
    }

    private sealed record Candidate(string SongId, string RelativePath, string AudioKey);

    /// <summary>
    /// One pass over the library; false when it is not fully done: the service is unavailable, or songs wait for their
    /// fingerprint (the fingerprint pass does not change the index version, so the next pass is a retry, not a change).
    /// </summary>
    internal async Task<bool> PassAsync(CancellationToken ct)
    {
        // "Jetzt prüfen" (retry the failed songs) holds until a pass got through.
        var retryFailed = _retryRequestedAt;
        var done = await PassCoreAsync(retryFailed, ct);
        if (done && _retryRequestedAt == retryFailed) _retryRequestedAt = null;
        return done;
    }

    private async Task<bool> PassCoreAsync(DateTimeOffset? retryFailed, CancellationToken ct)
    {
        string version;
        try
        {
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
            {
                timeout.CancelAfter(HealthTimeout);
                version = await analyzer.GetVersionAsync(timeout.Token);
            }

            _error = null;
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            if (_error == null) logger.LogWarning("Audio analysis service unreachable: {Message}", ex.Message);
            _error = $"Audioanalyse nicht erreichbar: {ex.Message}";
            // Analyses of replaced audio go even now: the mood playlists must not keep using them. Only after a change of the
            // library, not on every retry.
            var index = indexer.Version;
            if (index != _staleCheckedIndex)
            {
                var (_, stillWaiting) = await PendingAsync(null, null, ct);
                // Songs still waiting for their fingerprint may turn out replaced later: check again on the next retry.
                if (stillWaiting == 0) _staleCheckedIndex = index;
            }
            await CountAsync(null, ct);
            return false;
        }

        // The attempts start anew once per "jetzt prüfen", not in every pass until it got through.
        if (_clearAttempts)
        {
            _clearAttempts = false;
            _serviceFailures.Clear();
            _demoted.Clear();
        }
        var (pending, waiting) = await PendingAsync(version, retryFailed, ct);
        await CountAsync(version, ct);
        // Songs left out after failing too often are not work for this pass.
        pending = pending.Where(s => _serviceFailures.GetValueOrDefault((s.SongId, s.AudioKey)) < MaxServiceFailures)
            .OrderBy(s => _demoted.Contains((s.SongId, s.AudioKey))).ToList();
        if (pending.Count == 0) return waiting == 0;

        _total = pending.Count;
        _progress = 0;
        _running = true;
        notifier.Notify();
        logger.LogInformation("Audio analysis: {Count} songs to analyze (version {Version})", pending.Count, version);

        var started = DateTime.UtcNow;
        var batch = new List<AudioAnalysis>();
        var streak = new List<(string, string)>();
        var readStreak = new List<(string, string)>();
        var serviceWorked = false; // a song of this pass was answered: the service works
        var readWorked = false; // a file of this pass could be read: the library is there
        var readFailed = new List<(string, string)>();
        try
        {
            foreach (var song in pending)
            {
                ct.ThrowIfCancellationRequested();
                var songKey = (song.SongId, song.AudioKey);
                if (_serviceFailures.GetValueOrDefault(songKey) >= MaxServiceFailures)
                {
                    // Failed in the service too often: left out, so it cannot hold up the songs after it.
                    _progress++;
                    continue;
                }

                var analysis = new AudioAnalysis { SongId = song.SongId, AudioKey = song.AudioKey, Version = version, AnalyzedAt = DateTimeOffset.UtcNow };
                var path = storage.LibraryPath(song.RelativePath);
                try
                {
                    var r = await analyzer.AnalyzeAsync(path, ct);
                    Fill(analysis, r);
                    readWorked = true;
                    streak.Clear();
                    readStreak.Clear();
                    serviceWorked = true;
                    _demoted.Remove(songKey);
                }
                catch (AnalyzerFileException ex)
                {
                    readWorked = true;
                    streak.Clear();
                    readStreak.Clear();
                    serviceWorked = true;
                    // The service cannot decode the file (damaged, too short): remembered, tried again with new audio, a new
                    // version or "Audioanalyse jetzt prüfen".
                    logger.LogWarning("Could not analyze {Path}: {Message}", song.RelativePath, ex.Message);
                    analysis.Error = ex.Message;
                }
                // Also a failed upload of a file that cannot be read now: the share went away while it was sent.
                catch (Exception ex) when ((ex is IOException and not System.Net.Http.HttpIOException) || ex is UnauthorizedAccessException
                                           || (ex is HttpRequestException or System.Net.Http.HttpIOException && !ct.IsCancellationRequested && !Readable(path)))
                {
                    // Reading the library file failed (gone since the index read it, the share briefly away): not stored,
                    // the next passes try again. The attempt counts only if other files of this pass could be read (see the
                    // end of the pass); a song that stays unreadable is left out after a few attempts then.
                    readFailed.Add(songKey);
                    readStreak.Add(songKey);
                    streak.Clear();
                    logger.LogWarning("Could not read {Path}: {Message}", song.RelativePath, ex.Message);
                    if (readStreak.Count >= MaxConsecutiveServiceFailures)
                    {
                        // Many files in a row: the library is away, never the songs' fault; nothing counts for this pass.
                        readFailed.Clear();
                        foreach (var k in readStreak) _demoted.Add(k);
                        logger.LogWarning("Audio analysis stopped: {Count} library files in a row not readable", readStreak.Count);
                        _error = $"Bibliothek nicht lesbar: {ex.Message}";
                        return false;
                    }

                    waiting++;
                    _progress++;
                    continue;
                }
                catch (Exception ex) when (!ct.IsCancellationRequested)
                {
                    readWorked = true; // sent completely or still readable (otherwise the branch above)
                    // The service went away: keep what is done and try again later.
                    var health = await HealthAsync(version, ct);
                    if (health == Health.NewVersion)
                    {
                        // Updated while the pass ran: the song is not to blame; start again with the new version.
                        logger.LogInformation("Audio analysis service has a new version; starting over");
                        RunNow();
                        return false;
                    }

                    if (health == Health.Down)
                    {
                        // Counted for this song too: if it is what brings the service down, it is left out after a few
                        // passes instead of being the first song of every pass.
                        _serviceFailures[songKey] = _serviceFailures.GetValueOrDefault(songKey) + 1;
                        logger.LogWarning("Audio analysis stopped: {Message}", ex.Message);
                        _error = $"Audioanalyse nicht erreichbar: {ex.Message}";
                        return false;
                    }

                    // Still healthy, but this song failed (timeout, it made the service restart): tried again in the next
                    // passes, left out after a few attempts. Never stored as failed.
                    var failures = _serviceFailures[songKey] = _serviceFailures.GetValueOrDefault(songKey) + 1;
                    streak.Add(songKey);
                    readStreak.Clear();
                    logger.LogWarning("Could not analyze {Path} (attempt {Attempt}): {Message}", song.RelativePath, failures, ex.Message);
                    if (streak.Count >= MaxConsecutiveServiceFailures)
                    {
                        // Several songs in a row fail although /health answers. The pass stops and tries again later; the
                        // songs come last next time. If earlier songs of this pass worked, these songs are bad and their
                        // attempts count; otherwise the service is broken and they do not.
                        EndStreak(streak, countAttempts: serviceWorked);
                        logger.LogWarning("Audio analysis stopped: {Count} songs in a row failed", streak.Count);
                        _error = $"Audioanalyse gestört: {ex.Message}";
                        return false;
                    }

                    waiting++;
                    _progress++;
                    continue;
                }

                batch.Add(analysis);
                _progress++;
                // Saved in small batches, so a restart loses little; the pages (progress) are told then, not for every song.
                if (batch.Count >= 25 || DateTime.UtcNow - started > TimeSpan.FromMinutes(1))
                {
                    await SaveAsync(batch, ct);
                    started = DateTime.UtcNow;
                    notifier.Notify();
                }
            }
        }
        finally
        {
            // Unreadable files count only if the library is there (other files read, or its folder has content): an away
            // share is never the songs' fault.
            if (readFailed.Count > 0 && (readWorked || LibraryHasContent()))
                foreach (var k in readFailed)
                    _serviceFailures[k] = _serviceFailures.GetValueOrDefault(k) + 1;

            try
            {
                if (batch.Count > 0) await SaveAsync(batch, CancellationToken.None);
                if (_unpublished) PublishCatalog();
                await CountAsync(version, CancellationToken.None);
            }
            finally
            {
                _running = false;
            }
        }

        logger.LogInformation("Audio analysis: {Count} songs analyzed", _progress);
        return waiting == 0;
    }

    /// <summary>A streak stopped the pass: its songs come last next time; their attempts count only if asked.</summary>
    private void EndStreak(List<(string, string)> streak, bool countAttempts)
    {
        foreach (var k in streak)
        {
            _demoted.Add(k);
            if (!countAttempts && --_serviceFailures[k] <= 0) _serviceFailures.Remove(k);
        }
    }

    private bool LibraryHasContent()
    {
        try
        {
            return Directory.EnumerateFileSystemEntries(storage.LibraryRoot).Any();
        }
        catch (Exception)
        {
            return false;
        }
    }

    internal static bool Readable(string path)
    {
        try
        {
            using var file = File.OpenRead(path);
            file.ReadByte();
            return true;
        }
        catch (Exception)
        {
            return false;
        }
    }

    /// <summary>The service answers again with the same version (after a restart it gets 90 seconds to load its models).</summary>
    private enum Health { Healthy, NewVersion, Down }

    private async Task<Health> HealthAsync(string version, CancellationToken ct)
    {
        // At most 90 seconds in all, also when each attempt waits for its timeout.
        var until = DateTime.UtcNow + HealthWait;
        for (var attempt = 0; attempt < 18 && DateTime.UtcNow < until; attempt++)
        {
            try
            {
                // Its own short timeout: a service that takes connections but does not answer must not stall the pass.
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeout.CancelAfter(HealthTimeout);
                return await analyzer.GetVersionAsync(timeout.Token) == version ? Health.Healthy : Health.NewVersion;
            }
            catch (Exception) when (!ct.IsCancellationRequested)
            {
                await Task.Delay(HealthRetryDelay, ct);
            }
        }

        return Health.Down;
    }

    internal static void Fill(AudioAnalysis a, AnalyzerResult r)
    {
        a.Error = null;
        a.Bpm = r.Bpm;
        a.Happy = r.Happy;
        a.Sad = r.Sad;
        a.Relaxed = r.Relaxed;
        a.Aggressive = r.Aggressive;
        a.Party = r.Party;
        a.Danceable = r.Danceable;
        a.Voice = r.Voice;
        a.Acoustic = r.Acoustic;
        a.Electronic = r.Electronic;
        a.Approachability = r.Approachability;
        a.Engagement = r.Engagement;
        a.Genres = r.Genres;
    }

    /// <summary>Songs to analyze, and the number of songs that wait for their fingerprint.</summary>
    /// <param name="retryFailed">Songs stored as failed before this time are analyzed again too.</param>
    /// <param name="version">Null: the service is not reachable; only analyses of replaced audio are dropped.</param>
    private async Task<(List<Candidate> Pending, int Waiting)> PendingAsync(string? version, DateTimeOffset? retryFailed, CancellationToken ct)
    {
        var settings = await settingsService.GetAsync(ct);
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var songs = await db.Library.AsNoTracking().Where(e => e.SongId != null)
            .OrderByDescending(e => e.AddedAt).ThenByDescending(e => e.Id)
            .Select(e => new { e.SongId, e.RelativePath, e.Fingerprint, e.FingerprintFailed, e.FileSize, e.FileModifiedUtc })
            .ToListAsync(ct);
        var done = await db.AudioAnalyses.AsNoTracking().Select(a => new { a.SongId, a.AudioKey, a.Version, Failed = a.Error != null, a.AnalyzedAt })
            .ToDictionaryAsync(a => a.SongId, ct);

        var pending = new List<Candidate>();
        var waiting = 0;
        var stale = new List<string>();
        foreach (var s in songs)
        {
            var key = AudioKey(s.Fingerprint, s.FingerprintFailed, settings.LibraryFingerprinting, s.FileSize, s.FileModifiedUtc);
            if (key == null)
            {
                waiting++;
                continue;
            }

            if (done.TryGetValue(s.SongId!, out var d))
            {
                if (d.AudioKey == key && d.Version == version && !(d.Failed && d.AnalyzedAt < retryFailed)) continue;
                // New audio: the old analysis no longer describes it, the mood playlists must not use it meanwhile.
                if (d.AudioKey != key) stale.Add(s.SongId!);
            }

            if (version != null) pending.Add(new Candidate(s.SongId!, s.RelativePath, key));
        }

        if (stale.Count > 0)
        {
            foreach (var chunk in stale.Chunk(500))
                await db.AudioAnalyses.Where(a => chunk.Contains(a.SongId)).ExecuteDeleteAsync(ct);
            PublishCatalog();
        }

        // Analyses of songs that left the library. Not when most would go: an empty or half-mounted library (the share away)
        // would otherwise cost the analysis of every song; the songs come back with their IDs.
        var gone = done.Keys.Except(songs.Select(s => s.SongId!)).ToList();
        var suspicious = gone.Count > 0 && (songs.Count == 0 || (gone.Count > 10 && gone.Count * 2 > done.Count));
        // Still so after a day: the songs were really removed, the analyses go.
        if (!suspicious) _orphansKeptSince = null;
        else _orphansKeptSince ??= DateTime.UtcNow;
        if (suspicious && DateTime.UtcNow - _orphansKeptSince < OrphanGrace)
            logger.LogWarning("Audio analysis: {Count} of {Total} analyses belong to songs not in the library; kept, the library may be away", gone.Count, done.Count);
        else if (gone.Count > 0)
        {
            foreach (var chunk in gone.Chunk(500))
                await db.AudioAnalyses.Where(a => chunk.Contains(a.SongId)).ExecuteDeleteAsync(ct);
            Interlocked.Increment(ref _version);
        }

        return (pending, waiting);
    }

    private async Task SaveAsync(List<AudioAnalysis> batch, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var ids = batch.Select(a => a.SongId).ToList();
        var existing = await db.AudioAnalyses.Where(a => ids.Contains(a.SongId)).ToDictionaryAsync(a => a.SongId, ct);
        foreach (var a in batch)
        {
            if (existing.TryGetValue(a.SongId, out var old)) db.Entry(old).CurrentValues.SetValues(a);
            else db.AudioAnalyses.Add(a);
        }

        await db.SaveChangesAsync(ct);
        batch.Clear();
        _unpublished = true;
        // The playlists fill up while a long pass runs, but the catalog is rebuilt every few minutes, not for every batch.
        if (DateTime.UtcNow - _published > TimeSpan.FromMinutes(5)) PublishCatalog();
    }

    private DateTime _published = DateTime.MinValue;

    // Analyses stored since the catalog was last told: only then is a rebuild worth it.
    private bool _unpublished;

    /// <summary>Lets <see cref="Catalog.MediaCatalog"/> rebuild with the stored analyses.</summary>
    internal void PublishCatalog()
    {
        _published = DateTime.UtcNow;
        _unpublished = false;
        Interlocked.Increment(ref _version);
    }

    private async Task CountAsync(string? version, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var songs = await db.Library.CountAsync(e => e.SongId != null, ct);
        // Only songs in the library: analyses kept while the library is away do not count.
        var inLibrary = db.AudioAnalyses.Where(a => db.Library.Any(e => e.SongId == a.SongId));
        var current = version == null ? inLibrary : inLibrary.Where(a => a.Version == version);
        var analyzed = await current.CountAsync(a => a.Error == null, ct);
        var failed = await current.CountAsync(a => a.Error != null, ct);
        _counts = (analyzed, failed, songs);
    }

    /// <summary>The analysis of a song's current audio (<paramref name="audioKey"/>, see <see cref="AudioKey"/>), if there is one without error.</summary>
    public async Task<AudioAnalysis?> GetAsync(string songId, string audioKey, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.AudioAnalyses.AsNoTracking().FirstOrDefaultAsync(a => a.SongId == songId && a.AudioKey == audioKey && a.Error == null, ct);
    }
}
