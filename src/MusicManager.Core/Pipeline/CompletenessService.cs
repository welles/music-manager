using System.Globalization;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Core.Pipeline;

/// <param name="Checked">Library songs checked as they are now.</param>
/// <param name="Truncated">Songs that are cut short.</param>
/// <param name="Suspicious">Songs worth a look: much shorter than the original, or an abrupt end without a known length.</param>
public sealed record CompletenessState(bool Running, int Songs, int Checked, int Truncated, int Suspicious);

/// <summary>Result of one check, with the length it was compared with.</summary>
public sealed record CompletenessResult(CompletenessVerdict Verdict, double Duration, ReferenceLength? Original)
{
    public string? Text => CompletenessRules.Describe(Verdict, Duration, Original?.Seconds, Original?.Source);
}

/// <summary>
/// Finds songs that are cut short (<see cref="CompletenessRules"/>): every new file before it is filed, and the whole
/// library in the background – after the start and whenever the index changed, only songs not checked as they are now.
/// Only reads the files.
/// </summary>
public sealed class CompletenessService(
    IDbContextFactory<AppDbContext> dbFactory,
    AudioTools audio,
    MusicBrainzService musicBrainz,
    ExternalSourceService external,
    SettingsService settingsService,
    LibraryIndexer indexer,
    Storage storage,
    PipelineNotifier notifier,
    ILogger<CompletenessService> logger) : BackgroundService
{
    private static readonly TimeSpan Idle = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan Retry = TimeSpan.FromMinutes(15);

    /// <summary>This many unreadable files in a row: the library is away, not the songs are broken.</summary>
    private const int MaxFailuresInARow = 5;

    // Songs that could not be measured; tried again after a restart or when the song changes.
    private readonly HashSet<(string SongId, string Key)> _failed = [];
    private volatile bool _running;

    /// <summary>
    /// What a stored check belongs to: another length (replaced audio) or another recording (another original) is checked
    /// again; new tags or a move keep it. Not the fingerprint: it covers only the first two minutes, a cut song and its
    /// complete replacement can share it.
    /// </summary>
    public static string Key(double? duration, string? recordingId) =>
        $"{(duration ?? 0).ToString("0.0", CultureInfo.InvariantCulture)}|{recordingId}";

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        // Let the app start up and the index settle first.
        await Task.Delay(TimeSpan.FromSeconds(45), stoppingToken);
        long seen = -1;
        while (!stoppingToken.IsCancellationRequested)
        {
            var wait = Idle;
            var index = indexer.Version;
            if (index != seen)
            {
                try
                {
                    if (await PassAsync(stoppingToken)) seen = index;
                    else wait = Retry;
                }
                catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
                {
                    logger.LogError(ex, "Checking the library for cut songs failed");
                    wait = Retry;
                }
            }

            await Task.Delay(wait, stoppingToken);
        }
    }

    private sealed record Song(string SongId, string RelativePath, double Duration, string? MbRecordingId, string? Isrc);

    /// <summary>One pass over the songs not checked yet; false when some have to wait (source or library unreachable).</summary>
    internal async Task<bool> PassAsync(CancellationToken ct)
    {
        List<Song> pending;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            var songs = await db.Library.AsNoTracking().Where(e => e.SongId != null && e.DurationSeconds != null)
                .OrderByDescending(e => e.AddedAt).ThenByDescending(e => e.Id)
                .Select(e => new Song(e.SongId!, e.RelativePath, e.DurationSeconds!.Value, e.MbRecordingId, e.Isrc)).ToListAsync(ct);
            var done = await db.CompletenessChecks.AsNoTracking().Where(c => !c.Preliminary).ToDictionaryAsync(c => c.SongId, c => c.Key, ct);
            pending = songs.Where(s => Key(s.Duration, s.MbRecordingId) is var key && done.GetValueOrDefault(s.SongId) != key
                                       && !_failed.Contains((s.SongId, key))).ToList();
        }

        if (pending.Count == 0) return true;
        logger.LogInformation("Checking {Count} library songs for a cut end", pending.Count);
        var settings = await settingsService.GetAsync(ct);
        var complete = true;
        var measured = false;
        var failures = new List<(string, string)>();
        _running = true;
        try
        {
            foreach (var chunk in pending.Chunk(100))
            {
                var results = new List<CompletenessCheck>();
                var imports = await ImportsAsync(chunk.Select(s => s.RelativePath).ToList(), ct);
                try
                {
                    foreach (var song in chunk)
                    {
                        ct.ThrowIfCancellationRequested();
                        var key = Key(song.Duration, song.MbRecordingId);
                        TrackEnd end;
                        try
                        {
                            end = await audio.MeasureEndAsync(storage.LibraryPath(song.RelativePath), song.Duration, ct);
                        }
                        catch (Exception ex) when (!ct.IsCancellationRequested)
                        {
                            logger.LogWarning("Could not read the end of {Path}: {Message}", song.RelativePath, ex.Message);
                            failures.Add((song.SongId, key));
                            if (failures.Count < MaxFailuresInARow) continue;
                            failures.Clear();
                            return false;
                        }

                        // Others can be read, so those songs themselves are the problem.
                        measured = true;
                        _failed.UnionWith(failures);
                        failures.Clear();
                        var import = imports.GetValueOrDefault(song.RelativePath);
                        var known = import == null ? [] : KnownLengths(import, song.MbRecordingId, song.Isrc);
                        var (result, sourceFailed) = await JudgeAsync(song.Duration, end, known, song.MbRecordingId, song.Isrc, settings, ct);
                        // Without the missing answer the verdict may still change: shown already, asked again in the next pass.
                        if (sourceFailed) complete = false;
                        results.Add(new CompletenessCheck
                        {
                            SongId = song.SongId, Key = key, Verdict = result.Verdict, Preliminary = sourceFailed,
                            OriginalSeconds = result.Original?.Seconds, OriginalSource = result.Original?.Source,
                            // Filed although the check held it back: decided already.
                            Accepted = import is { CompletenessAccepted: true, DurationSeconds: { } d } && Math.Abs(d - song.Duration) < 1,
                        });
                        if (result.Verdict != CompletenessVerdict.Complete)
                            logger.LogInformation("{Path}: {Finding}", song.RelativePath, result.Text);
                    }
                }
                finally
                {
                    await SaveAsync(results);
                }
            }

            if (measured) _failed.UnionWith(failures);
            else if (failures.Count > 0) complete = false;
        }
        finally
        {
            _running = false;
            notifier.Notify();
        }

        return complete;
    }

    /// <summary>The inbox records the songs were filed from: they know the lengths without asking any source again.</summary>
    private async Task<Dictionary<string, TrackFile>> ImportsAsync(List<string> paths, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var files = await db.Files.AsNoTracking().Where(f => f.Status == FileStatus.Done && f.TargetPath != null && paths.Contains(f.TargetPath))
            .ToListAsync(ct);
        // A replaced song has several: the newest is the file that is there now.
        return files.GroupBy(f => f.TargetPath!).ToDictionary(g => g.Key, g => g.MaxBy(f => f.CompletedAt ?? f.UpdatedAt)!);
    }

    private async Task SaveAsync(List<CompletenessCheck> results)
    {
        if (results.Count == 0) return;
        await using var db = await dbFactory.CreateDbContextAsync();
        var ids = results.Select(r => r.SongId).ToList();
        var existing = await db.CompletenessChecks.Where(c => ids.Contains(c.SongId)).ToDictionaryAsync(c => c.SongId);
        foreach (var r in results)
        {
            if (existing.TryGetValue(r.SongId, out var old))
            {
                // Confirmed by the user meanwhile or before: stays so for the same audio.
                if (old.Key == r.Key) r.Accepted |= old.Accepted;
                db.Entry(old).CurrentValues.SetValues(r);
            }
            else db.CompletenessChecks.Add(r);
        }

        await db.SaveChangesAsync();
        notifier.Notify();
    }

    /// <summary>Checks a new file as it would be filed (<paramref name="converted"/>); null when its length is unknown.</summary>
    public async Task<CompletenessResult?> CheckNewAsync(TrackFile file, string converted, AppSettings settings, CancellationToken ct)
    {
        if ((await audio.ProbeAsync(converted, ct)).DurationSeconds is not { } duration) return null;
        var recording = file.FinalTags?.MbRecordingId;
        var isrc = file.FinalTags?.Isrc;
        var end = await audio.MeasureEndAsync(converted, duration, ct);
        // A source that does not answer changes nothing here: judged by what is known, in doubt it goes to the review.
        return (await JudgeAsync(duration, end, KnownLengths(file, recording, isrc), recording, isrc, settings, ct)).Result;
    }

    /// <summary>Lengths of the original the file's candidates and external matches brought along (not YouTube: videos have intros).</summary>
    internal static List<ReferenceLength> KnownLengths(TrackFile file, string? recordingId, string? isrc)
    {
        var lengths = new List<ReferenceLength>();
        if (recordingId != null && file.Candidates.FirstOrDefault(c => c.RecordingId == recordingId)?.RecordingLengthSeconds is { } mb)
            lengths.Add(new ReferenceLength(mb, "MusicBrainz"));
        // The score counts the length too, so a cut file rates its own track lower: the same ISRC counts as well.
        lengths.AddRange(file.ExternalMatches
            .Where(m => m.Source != "youtube" && m.DurationSeconds != null
                        && (m.FromTagLink || m.Score >= 0.9 || (m.Isrc != null && string.Equals(m.Isrc, isrc, StringComparison.OrdinalIgnoreCase))))
            .Select(m => new ReferenceLength(m.DurationSeconds!.Value, MatchingPipeline.SourceName(m.Source))));
        return lengths;
    }

    /// <summary>
    /// Judges with the known lengths and asks the sources only when those leave a doubt: first MusicBrainz if no length is
    /// known, then Spotify and Deezer by ISRC, whose length may confirm a file that MusicBrainz lists longer.
    /// </summary>
    private async Task<(CompletenessResult Result, bool SourceFailed)> JudgeAsync(double duration, TrackEnd end, List<ReferenceLength> lengths,
        string? recordingId, string? isrc, AppSettings settings, CancellationToken ct)
    {
        var failed = false;
        if (lengths.Count == 0 && Guid.TryParse(recordingId, out _))
        {
            try
            {
                if ((await musicBrainz.GetRecordingAsync(recordingId!, 1, "tag", ct)).LengthSeconds is { } length)
                    lengths.Add(new ReferenceLength(length, "MusicBrainz"));
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                // A recording MusicBrainz no longer knows is an answer, an outage is not.
                failed = MusicBrainzService.IsTransient(ex);
                logger.LogWarning("No length of recording {Recording}: {Message}", recordingId, ex.Message);
            }
        }

        if (!end.Damaged && !string.IsNullOrWhiteSpace(isrc)
            && (lengths.Count == 0 || CompletenessRules.Judge(duration, end, lengths) != CompletenessVerdict.Complete))
        {
            var (more, answered) = await external.LengthsByIsrcAsync(isrc, settings, ct);
            lengths.AddRange(more);
            failed |= !answered;
        }

        // Whatever a failed source would say, a file that is fine already stays fine.
        var verdict = CompletenessRules.Judge(duration, end, lengths);
        var decided = end.Damaged || (verdict == CompletenessVerdict.Complete && lengths.Count > 0);
        return (new CompletenessResult(verdict, duration, CompletenessRules.Closest(duration, lengths)), failed && !decided);
    }

    /// <summary>"Ist vollständig": the findings of these songs are settled until their audio or recording changes.</summary>
    public async Task<int> AcceptAsync(IReadOnlyCollection<string> songIds, CancellationToken ct = default)
    {
        var count = 0;
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        foreach (var ids in songIds.Chunk(500))
            count += await db.CompletenessChecks.Where(c => ids.Contains(c.SongId) && c.Verdict != CompletenessVerdict.Complete && !c.Accepted)
                .ExecuteUpdateAsync(s => s.SetProperty(c => c.Accepted, true), ct);
        notifier.Notify();
        return count;
    }

    public async Task<CompletenessState> GetStateAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var songs = await db.Library.AsNoTracking().Where(e => e.SongId != null)
            .Select(e => new { e.SongId, e.DurationSeconds, e.MbRecordingId }).ToListAsync(ct);
        var checks = await db.CompletenessChecks.AsNoTracking().ToDictionaryAsync(c => c.SongId, ct);
        var current = songs.Select(s => checks.GetValueOrDefault(s.SongId!) is { } c && c.Key == Key(s.DurationSeconds, s.MbRecordingId) ? c : null)
            .OfType<CompletenessCheck>().ToList();
        var open = current.Where(c => !c.Accepted).ToList();
        return new CompletenessState(_running, songs.Count, current.Count, open.Count(c => c.Verdict == CompletenessVerdict.Truncated),
            open.Count(c => c.Verdict is CompletenessVerdict.TooShort or CompletenessVerdict.EndsAbruptly));
    }
}
