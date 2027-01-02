using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Core.Pipeline;

/// <summary>Actions from the frontend: decisions in the review queue, manual tagging, retry, discard.</summary>
public sealed class ReviewService(
    IDbContextFactory<AppDbContext> dbFactory,
    MatchingPipeline pipeline,
    MusicBrainzService musicBrainz,
    ExternalSourceService external,
    CoverArtService coverArt,
    SettingsService settingsService,
    Storage storage,
    WorkQueue queue,
    PipelineNotifier notifier)
{
    /// <summary>Statuses in which a file still waits for a decision.</summary>
    public static readonly FileStatus[] OpenStatuses = [FileStatus.NeedsReview, FileStatus.NotInMusicBrainz, FileStatus.Error];

    /// <summary>Builds the tag preview for a candidate without changing the file.</summary>
    public async Task<TrackFile> PreviewCandidateAsync(int fileId, string candidateKey, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.AsNoTracking().FirstAsync(f => f.Id == fileId, ct);
        var candidate = file.Candidates.First(c => c.Key == candidateKey);
        await pipeline.BuildFinalTagsAsync(file, candidate, await settingsService.GetAsync(ct), ct);
        return file;
    }

    /// <summary>Tags a Spotify/Deezer/YouTube match would produce – nothing is saved.</summary>
    public async Task<TrackFile> PreviewExternalAsync(int fileId, string matchKey, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.AsNoTracking().FirstAsync(f => f.Id == fileId, ct);
        var match = file.ExternalMatches.First(m => m.Key == matchKey);
        await pipeline.BuildManualTagsAsync(file, ExternalSourceService.ToTagSet(match), ct);
        file.ExternalSource = match.Source;
        file.Decision = DecisionSource.External;
        file.SelectedCandidateKey = null;
        return file;
    }

    /// <summary>Chooses a candidate from the list and files it.</summary>
    public async Task ChooseCandidateAsync(int fileId, string candidateKey, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        var candidate = file.Candidates.First(c => c.Key == candidateKey);
        file.SelectedCandidateKey = candidateKey;
        file.Decision = DecisionSource.Manual;
        await pipeline.BuildFinalTagsAsync(file, candidate, await settingsService.GetAsync(ct), ct);
        Approve(file, "Release manuell gewählt");
        await db.SaveChangesAsync(ct);
        queue.Enqueue(new WorkItem(WorkKind.WriteFile, file.Id));
        notifier.Notify();
    }

    /// <summary>
    /// Chooses another MusicBrainz candidate for a file that is in the library already: the library file gets the tags
    /// and cover of the candidate and moves to its new path. Song ID, plays, favorites and playlists stay with it.
    /// </summary>
    public async Task RebookCandidateAsync(int fileId, string candidateKey, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        var candidate = file.Candidates.FirstOrDefault(c => c.Key == candidateKey)
                        ?? throw new InvalidOperationException("Kandidat nicht gefunden");
        var current = await FindFiledAsync(file, ct);
        file.SelectedCandidateKey = candidateKey;
        file.Decision = DecisionSource.Manual;
        file.ExternalSource = null;
        await pipeline.BuildFinalTagsAsync(file, candidate, await settingsService.GetAsync(ct), ct);
        await pipeline.RefileAsync(file, current, ct);
        await db.SaveChangesAsync(CancellationToken.None);
        notifier.Notify();
    }

    /// <summary>Like <see cref="RebookCandidateAsync"/> with the tags and cover of a Spotify/Deezer/YouTube match.</summary>
    public async Task RebookExternalAsync(int fileId, string matchKey, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        var match = file.ExternalMatches.FirstOrDefault(m => m.Key == matchKey)
                    ?? throw new InvalidOperationException("Vorschlag nicht gefunden");
        var current = await FindFiledAsync(file, ct);
        await pipeline.BuildManualTagsAsync(file, ExternalSourceService.ToTagSet(match), ct);
        file.ExternalSource = match.Source;
        file.Decision = DecisionSource.External;
        file.SelectedCandidateKey = null;
        file.ManualCoverFile = null;
        await DownloadCoverAsync(file, match, ct);
        MatchingPipeline.AddEvent(file, $"Tags aus {MatchingPipeline.SourceName(match.Source)} übernommen: {match.Title} ({match.Album})");
        try
        {
            await pipeline.RefileAsync(file, current, ct);
        }
        catch
        {
            // Not rebooked: the downloaded cover is not needed.
            if (file.ManualCoverFile != null) File.Delete(file.ManualCoverFile);
            throw;
        }

        await db.SaveChangesAsync(CancellationToken.None);
        notifier.Notify();
    }

    /// <summary>The library path of a filed file; throws when it is not filed or no longer in the library.</summary>
    private async Task<string> FindFiledAsync(TrackFile file, CancellationToken ct)
    {
        if (file.Status != FileStatus.Done) throw new InvalidOperationException("Die Datei ist nicht einsortiert");
        return await pipeline.FindInLibraryAsync(file, ct)
               ?? throw new InvalidOperationException($"Die Datei ist nicht mehr in der Bibliothek ({file.TargetPath})");
    }

    /// <summary>Downloads the cover of an external match as the file's manual cover (if it has one).</summary>
    private async Task DownloadCoverAsync(TrackFile file, ExternalMatch match, CancellationToken ct)
    {
        if (match.CoverUrl == null || await coverArt.DownloadAsync(match.CoverUrl, MatchingPipeline.SourceName(match.Source), ct) is not { } cover)
            return;
        Directory.CreateDirectory(Path.Combine(storage.WorkRoot, "covers"));
        file.ManualCoverFile = Path.Combine(storage.WorkRoot, "covers", $"{Guid.NewGuid():N}.img");
        await File.WriteAllBytesAsync(file.ManualCoverFile, cover.Data, ct);
    }

    /// <summary>
    /// A file with finished tags that only waits for a yes: a tag preview (automatic filing is off), or a file held back
    /// because it looks cut short.
    /// </summary>
    public static bool CanApprove(TrackFile f) =>
        f.Status == FileStatus.NeedsReview && f.FinalTags != null && (f.SelectedCandidateKey != null || f.CompletenessWarning != null);

    /// <summary>Confirms a file that <see cref="CanApprove"/>; one that looks cut short is then filed as it is.</summary>
    public async Task ApproveAsync(int fileId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        if (file.FinalTags == null) throw new InvalidOperationException("Keine Tag-Vorschau vorhanden");
        if (file.CompletenessWarning != null)
        {
            file.CompletenessAccepted = true;
            Approve(file, $"Trotzdem einsortieren: {file.CompletenessWarning}");
        }
        else
        {
            Approve(file, "Vorschau bestätigt");
        }

        await db.SaveChangesAsync(ct);
        queue.Enqueue(new WorkItem(WorkKind.WriteFile, file.Id));
        notifier.Notify();
    }

    public Task<List<ReleaseAppearance>> SearchReleasesAsync(string query, CancellationToken ct = default) =>
        musicBrainz.SearchReleasesAsync(query, 25, ct);

    /// <summary>Statuses in which a found Spotify/Deezer track may be added: waiting for a decision (to choose) or filed (to rebook).</summary>
    public static readonly FileStatus[] ExternalSearchStatuses = [.. OpenStatuses, FileStatus.Done];

    /// <summary>One add at a time: each saves the file's whole list of matches, two at once would lose one.</summary>
    private readonly SemaphoreSlim _addMatchLock = new(1, 1);

    /// <summary>Free search in Spotify or Deezer ("spotify", "deezer"), the hits rated against the file; nothing is saved.</summary>
    public async Task<List<ExternalMatch>> SearchExternalAsync(int fileId, string source, string query, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.AsNoTracking().FirstAsync(f => f.Id == fileId, ct);
        var hits = await external.SearchFreeAsync(source, query, file.CleanedTags ?? file.OriginalTags, Path.GetFileNameWithoutExtension(file.FileName),
            file.DurationSeconds, ct);
        return hits.OrderByDescending(m => m.Score).ToList();
    }

    /// <summary>
    /// Adds a track found by <see cref="SearchExternalAsync"/> to the file's matches (loaded again with all its data), where
    /// it can be previewed, chosen or – for a filed song – rebooked like the matches of the automatic search.
    /// </summary>
    public async Task<ExternalMatch> AddExternalMatchAsync(int fileId, string source, string trackId, CancellationToken ct = default)
    {
        var match = await external.GetTrackAsync(source, trackId, ct)
                    ?? throw new InvalidOperationException($"{MatchingPipeline.SourceName(source)} kennt den Titel nicht ({trackId})");
        await _addMatchLock.WaitAsync(ct);
        try
        {
            return await SaveExternalMatchAsync(fileId, source, match, ct);
        }
        finally
        {
            _addMatchLock.Release();
        }
    }

    private async Task<ExternalMatch> SaveExternalMatchAsync(int fileId, string source, ExternalMatch match, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        // While the pipeline works on the file it would overwrite the list (and the match would be lost).
        if (!ExternalSearchStatuses.Contains(file.Status))
            throw new InvalidOperationException("Die Datei wird gerade verarbeitet – bitte gleich noch einmal versuchen");
        // Known already (e.g. from a link in the file's tags, rated 100 %): it stays as it is.
        if (file.ExternalMatches.FirstOrDefault(m => m.Key == match.Key) is { } known) return known;
        match.Score = ExternalSourceService.RateFor(match, file.CleanedTags ?? file.OriginalTags, Path.GetFileNameWithoutExtension(file.FileName),
            file.DurationSeconds);
        // A new list: the JSON column is only saved when EF sees a changed value.
        file.ExternalMatches = [.. file.ExternalMatches, match];
        MatchingPipeline.AddEvent(file, $"Aus der Suche in {MatchingPipeline.SourceName(source)} hinzugefügt: {match.Title} ({match.Album})");
        await db.SaveChangesAsync(ct);
        notifier.Notify();
        return match;
    }

    /// <summary>
    /// Assigns a release (e.g. from the manual search) to files. The track is found by recording ID
    /// (from the candidates) or by title and duration.
    /// </summary>
    public async Task<List<string>> AssignReleaseAsync(IReadOnlyList<int> fileIds, string releaseId, CancellationToken ct = default)
    {
        var problems = new List<string>();
        var release = await musicBrainz.GetReleaseAsync(releaseId, ct);
        var settings = await settingsService.GetAsync(ct);
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var files = await db.Files.Where(f => fileIds.Contains(f.Id)).ToListAsync(ct);
        var used = new HashSet<string>();

        foreach (var file in files)
        {
            var tracks = release.Media.SelectMany(m => m.Tracks.Select(t => (Medium: m, Track: t))).ToList();
            var candidateRecordings = file.Candidates.Select(c => c.RecordingId).ToHashSet();
            var match = tracks.FirstOrDefault(t => candidateRecordings.Contains(t.Track.RecordingId));
            if (match.Track == null)
            {
                var title = file.CleanedTags?.Title ?? file.FileName;
                match = tracks.Where(t => !used.Contains(t.Track.TrackId))
                    .Select(t => (t, Score: TextUtil.Similarity(title, t.Track.Title)
                                           - (file.DurationSeconds != null && t.Track.LengthSeconds != null
                                               ? Math.Min(0.5, Math.Abs(file.DurationSeconds.Value - t.Track.LengthSeconds.Value) / 60)
                                               : 0)))
                    .Where(x => x.Score >= 0.6)
                    .OrderByDescending(x => x.Score).Select(x => x.t).FirstOrDefault();
            }

            if (match.Track == null)
            {
                problems.Add($"{file.FileName}: kein passender Track auf \"{release.Title}\" gefunden");
                continue;
            }

            used.Add(match.Track.TrackId);
            var candidate = new ReleaseCandidate
            {
                RecordingId = match.Track.RecordingId,
                RecordingTitle = match.Track.Title,
                RecordingArtist = CreditFormatter.Join(match.Track.Credits),
                RecordingLengthSeconds = match.Track.LengthSeconds,
                MatchScore = 1,
                MatchSource = "manual",
                Release = new ReleaseAppearance
                {
                    ReleaseId = release.ReleaseId, Title = release.Title, ReleaseGroupId = release.ReleaseGroupId,
                    PrimaryType = release.PrimaryType, SecondaryTypes = release.SecondaryTypes, Status = release.Status,
                    Country = release.Country, Date = release.Date, ArtistString = CreditFormatter.Join(release.Credits),
                    Formats = release.Media.Select(m => m.Format).OfType<string>().Distinct().ToList(),
                    TrackPosition = match.Track.Position, TrackCount = match.Medium.Tracks.Count, MediumPosition = match.Medium.Position,
                },
            };
            file.Candidates = [candidate, .. file.Candidates.Where(c => c.Key != candidate.Key)];
            file.SelectedCandidateKey = candidate.Key;
            file.Decision = DecisionSource.Manual;
            await pipeline.BuildFinalTagsAsync(file, candidate, settings, ct);
            Approve(file, $"Release \"{release.Title}\" manuell zugewiesen");
        }

        await db.SaveChangesAsync(ct);
        foreach (var f in files.Where(f => f.Status == FileStatus.Approved))
            queue.Enqueue(new WorkItem(WorkKind.WriteFile, f.Id));
        notifier.Notify();
        return problems;
    }

    /// <summary>
    /// Takes the tags of a Spotify/Deezer/YouTube match (the given one, or the best of each file) incl. cover.
    /// Returns files without a match.
    /// </summary>
    public Task<List<string>> ApplyExternalAsync(IReadOnlyList<int> fileIds, string? matchKey = null, CancellationToken ct = default) =>
        ApplyExternalAsync(fileIds, file => matchKey != null
            ? file.ExternalMatches.FirstOrDefault(m => m.Key == matchKey)
            : file.ExternalMatches.OrderByDescending(m => m.Score).FirstOrDefault(), ct);

    /// <summary>
    /// The 100 % match from <paramref name="source"/> ("deezer" or "spotify") for a file that MusicBrainz knows nothing
    /// about, not even a weak candidate. A link from the file's own tags wins over a search hit.
    /// </summary>
    public static ExternalMatch? PerfectMatch(TrackFile file, string source) =>
        file.Status == FileStatus.NotInMusicBrainz && file.Candidates.Count == 0
            ? file.ExternalMatches
                .Where(m => m.Source == source && m.Score >= PerfectScore)
                .OrderByDescending(m => m.FromTagLink)
                .FirstOrDefault()
            : null;

    // Scores are rounded to three decimals (ExternalSourceService.Rate), so 100 % is exactly 1.
    private const double PerfectScore = 0.9995;

    /// <summary>
    /// Takes the tags (incl. cover) from <paramref name="source"/> for every file in the queue with a
    /// <see cref="PerfectMatch"/> there. Returns the number of files taken over and the problems.
    /// </summary>
    public async Task<(int Applied, List<string> Problems)> ApplyPerfectExternalAsync(string source, CancellationToken ct = default)
    {
        List<int> ids;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            var candidates = await db.Files.AsNoTracking().Where(f => f.Status == FileStatus.NotInMusicBrainz).ToListAsync(ct);
            ids = candidates.Where(f => PerfectMatch(f, source) != null).Select(f => f.Id).ToList();
        }

        if (ids.Count == 0) return (0, []);
        var problems = await ApplyExternalAsync(ids, file => PerfectMatch(file, source), ct);
        return (ids.Count - problems.Count, problems);
    }

    /// <summary>
    /// Preset of the minimum score for <see cref="ApplyScoredCandidatesAsync"/>. The maximum depends on the tags and the folder
    /// (mostly 130–185). Of the songs filed automatically, only about 2 % had less than 100 points; the AI's yes guards the rest.
    /// </summary>
    public const double DefaultMinCandidateScore = 100;

    /// <summary>
    /// The best MusicBrainz candidate of a file in the queue that the button "MusicBrainz ab … Punkten" may take: the file
    /// waits for review, has no chosen candidate, and the AI's check said yes to exactly this candidate. Files "Nicht in
    /// MusicBrainz" never count: candidates they still carry are left over from an earlier run with other tags.
    /// The caller compares its <see cref="ReleaseCandidate.Score"/> with the threshold.
    /// </summary>
    public static ReleaseCandidate? ScoredCandidate(TrackFile file) =>
        file.Status == FileStatus.NeedsReview
        // Held back as cut short: its tags are decided already and must not be replaced.
        && file.CompletenessWarning == null
        && file.SelectedCandidateKey == null
        && file.Candidates.FirstOrDefault() is { } best
        && AiCheckOf(file) is { Accepted: true }
            ? best
            : null;

    /// <summary>The AI's yes/no on the file's current best candidate; null when it has not answered for that one.</summary>
    public static AiDecisionRecord? AiCheckOf(TrackFile file) =>
        file.AiCandidateCheck is { } c && file.Candidates.FirstOrDefault() is { } best
        && c.ReleaseId == best.Release.ReleaseId && c.RecordingId == best.RecordingId
            ? c
            : null;

    /// <summary>
    /// Files every file in the queue whose <see cref="ScoredCandidate"/> has at least <paramref name="minScore"/> points with
    /// that candidate. Returns the number of files taken over and the problems.
    /// </summary>
    public async Task<(int Applied, List<string> Problems)> ApplyScoredCandidatesAsync(double minScore, CancellationToken ct = default)
    {
        List<int> ids;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            var open = await db.Files.AsNoTracking().Where(f => f.Status == FileStatus.NeedsReview).ToListAsync(ct);
            ids = open.Where(f => ScoredCandidate(f)?.Score >= minScore).Select(f => f.Id).ToList();
        }

        var problems = new List<string>();
        var applied = 0;
        if (ids.Count == 0) return (0, problems);
        var settings = await settingsService.GetAsync(ct);
        try
        {
            for (var i = 0; i < ids.Count; i++)
            {
                // A context of its own per file, as in ApplyExternalAsync: every file is saved and queued on its own.
                await using var db = await dbFactory.CreateDbContextAsync(ct);
                var file = await db.Files.FirstOrDefaultAsync(f => f.Id == ids[i], ct);
                if (file == null) continue;
                // Decided or changed meanwhile: only what still qualifies is taken.
                if (ScoredCandidate(file) is not { } candidate || candidate.Score < minScore)
                {
                    problems.Add($"{file.FileName}: wartet nicht mehr mit diesem Kandidaten auf eine Entscheidung");
                    continue;
                }

                notifier.SetBackgroundActivity(
                    $"MusicBrainz-Kandidaten übernehmen ({i + 1}/{ids.Count}): {candidate.RecordingArtist} – {candidate.RecordingTitle}");
                try
                {
                    file.SelectedCandidateKey = candidate.Key;
                    file.Decision = DecisionSource.Ai;
                    file.ExternalSource = null;
                    await pipeline.BuildFinalTagsAsync(file, candidate, settings, ct);
                    Approve(file, $"Kandidat mit {candidate.Score:0.#} Punkten übernommen (ab {minScore:0.#} Punkten, KI-Vorprüfung: passt)");
                    await db.SaveChangesAsync(ct);
                    queue.Enqueue(new WorkItem(WorkKind.WriteFile, file.Id));
                    applied++;
                }
                catch (Exception e) when (!ct.IsCancellationRequested)
                {
                    // One failing file (a MusicBrainz timeout included) must not stop the rest.
                    problems.Add($"{file.FileName}: {e.Message}");
                }

                notifier.Notify();
            }
        }
        finally
        {
            notifier.SetBackgroundActivity(null);
        }

        return (applied, problems);
    }

    private async Task<List<string>> ApplyExternalAsync(IReadOnlyList<int> fileIds, Func<TrackFile, ExternalMatch?> pick, CancellationToken ct)
    {
        var problems = new List<string>();
        // Each file takes seconds (genre lookup with the MusicBrainz rate limit, title translation, cover download).
        // So every file is saved and queued for writing on its own, and the app bar shows the progress: with
        // hundreds of files nothing would otherwise be visible for many minutes, and a restart would lose it all.
        try
        {
            for (var i = 0; i < fileIds.Count; i++)
            {
                // A context of its own per file: a failing file is simply not saved and does not touch the others.
                await using var db = await dbFactory.CreateDbContextAsync(ct);
                var file = await db.Files.FirstOrDefaultAsync(f => f.Id == fileIds[i], ct);
                if (file == null) continue;
                // Decided meanwhile (by another batch, the web or the app): it must not be approved again, or a filed
                // song would be written once more from a file that is no longer in the inbox.
                if (!OpenStatuses.Contains(file.Status))
                {
                    problems.Add($"{file.FileName}: wartet nicht mehr auf eine Entscheidung");
                    continue;
                }

                var match = pick(file);
                if (match == null)
                {
                    problems.Add($"{file.FileName}: kein Vorschlag aus Spotify, Deezer oder YouTube");
                    continue;
                }

                var source = MatchingPipeline.SourceName(match.Source);
                notifier.SetBackgroundActivity($"Tags aus {source} übernehmen ({i + 1}/{fileIds.Count}): {match.Title}");
                try
                {
                    await pipeline.BuildManualTagsAsync(file, ExternalSourceService.ToTagSet(match), ct);
                    file.ExternalSource = match.Source;
                    file.Decision = DecisionSource.External;
                    await DownloadCoverAsync(file, match, ct);

                    Approve(file, $"Tags aus {source} übernommen: {match.Title} ({match.Album})");
                    await db.SaveChangesAsync(ct);
                    queue.Enqueue(new WorkItem(WorkKind.WriteFile, file.Id));
                }
                catch (Exception e) when (!ct.IsCancellationRequested)
                {
                    // One failing file must not stop (and, before, discard) the rest – an HTTP timeout
                    // (TaskCanceledException) included; only a real cancellation ends the loop.
                    problems.Add($"{file.FileName}: {e.Message}");
                }

                notifier.Notify();
            }
        }
        finally
        {
            notifier.SetBackgroundActivity(null);
        }

        return problems;
    }

    /// <summary>Manual tagging (fallback when the recording is not in MusicBrainz).</summary>
    public async Task ApplyManualTagsAsync(IReadOnlyList<(int FileId, TagSet Tags)> edits, byte[]? cover, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var ids = edits.Select(e => e.FileId).ToList();
        var files = await db.Files.Where(f => ids.Contains(f.Id)).ToListAsync(ct);
        // Decided elsewhere in the meantime (filed, discarded, deleted): tagging it again would file it a second time.
        if (files.Count != ids.Distinct().Count() || files.Any(f => !OpenStatuses.Contains(f.Status)))
            throw new NoLongerOpenException();

        string? coverPath = null;
        if (cover != null)
        {
            Directory.CreateDirectory(Path.Combine(storage.WorkRoot, "covers"));
            coverPath = Path.Combine(storage.WorkRoot, "covers", $"{Guid.NewGuid():N}.img");
            await File.WriteAllBytesAsync(coverPath, cover, ct);
        }

        foreach (var (fileId, tags) in edits)
        {
            var file = files.First(f => f.Id == fileId);
            await pipeline.BuildManualTagsAsync(file, tags, ct);
            file.ExternalSource = null;
            if (coverPath != null) file.ManualCoverFile = coverPath;
            Approve(file, "Manuell getaggt");
        }

        await db.SaveChangesAsync(ct);
        foreach (var f in files)
            queue.Enqueue(new WorkItem(WorkKind.WriteFile, f.Id));
        notifier.Notify();
    }

    /// <summary>
    /// Decision in the duplicate view. Keep new: the library file goes to the trash and the new one
    /// takes over its song ID (plays, favorites, playlists). Keep existing: the new file goes to the trash. Keep both: filed next to it.
    /// </summary>
    public async Task ResolveDuplicateAsync(int fileId, DuplicateDecision decision, int? libraryEntryId = null, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        // Decided elsewhere in the meantime (another tab, a bulk discard): a second decision would trash a file on its way.
        if (file.Status != FileStatus.Duplicate) throw new AlreadyDecidedException();
        if (file.FinalTags == null) throw new InvalidOperationException("Keine Tags zum Schreiben vorhanden");

        switch (decision)
        {
            case DuplicateDecision.KeepExisting:
                var path = storage.InboxPath(file.RelativePath);
                if (File.Exists(path))
                    file.TrashPath = storage.MoveToTrash(path, file.RelativePath);
                file.DuplicateDecision = decision;
                MatchingPipeline.SetStatus(file, FileStatus.Discarded, "Duplikat – vorhandene Version behalten");
                MatchingPipeline.AddEvent(file, "Duplikat: vorhandene Version behalten, neue Datei in den Papierkorb");
                await db.SaveChangesAsync(ct);
                notifier.Notify();
                return;

            case DuplicateDecision.KeepNew:
                var match = file.Duplicates.FirstOrDefault(d => d.LibraryEntryId == libraryEntryId)
                            ?? file.Duplicates.FirstOrDefault(d => d.Kind == DuplicateKind.Duplicate)
                            ?? throw new InvalidOperationException("Keine vorhandene Datei zum Ersetzen angegeben");
                file.ReplaceLibraryPath = match.RelativePath;
                file.DuplicateDecision = decision;
                Approve(file, $"Duplikat: neue Version ersetzt {match.RelativePath}");
                break;

            case DuplicateDecision.KeepBoth:
                file.DuplicateDecision = decision;
                Approve(file, "Duplikat: beide Versionen behalten");
                break;
        }

        await db.SaveChangesAsync(ct);
        queue.Enqueue(new WorkItem(WorkKind.WriteFile, file.Id));
        notifier.Notify();
    }

    /// <summary>
    /// "Keep existing" for the given duplicates in one go – each only if it is still open and all its matches are the same
    /// audio (<see cref="SameAudioChecker.IsSafeToDiscard"/>). Returns how many new files went to the trash.
    /// </summary>
    public async Task<int> DiscardSameAudioAsync(IReadOnlyCollection<int> fileIds, CancellationToken ct = default)
    {
        List<int> safe;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            safe = (await db.Files.AsNoTracking().Where(f => fileIds.Contains(f.Id) && f.Status == FileStatus.Duplicate).ToListAsync(ct))
                .Where(SameAudioChecker.IsSafeToDiscard).Select(f => f.Id).ToList();
        }

        return await KeepExistingAsync(safe, ct);
    }

    /// <summary>
    /// "Keep existing" for the given duplicates (the ones the user saw and confirmed) whose most similar library file is at
    /// least <paramref name="percent"/> % the same audio (<see cref="SameAudioChecker.IsAtLeast"/>) – each only if it is still
    /// open. Returns how many new files went to the trash.
    /// </summary>
    public async Task<int> DiscardSimilarAsync(IReadOnlyCollection<int> fileIds, int percent, CancellationToken ct = default)
    {
        List<int> ids;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            ids = (await db.Files.AsNoTracking().Where(f => fileIds.Contains(f.Id) && f.Status == FileStatus.Duplicate).ToListAsync(ct))
                .Where(f => SameAudioChecker.IsAtLeast(f, percent)).Select(f => f.Id).ToList();
        }

        return await KeepExistingAsync(ids, ct);
    }

    /// <summary>"Keep existing" for each file; files decided elsewhere in the meantime are left alone and not counted.</summary>
    private async Task<int> KeepExistingAsync(List<int> ids, CancellationToken ct)
    {
        var count = 0;
        foreach (var id in ids)
        {
            try
            {
                await ResolveDuplicateAsync(id, DuplicateDecision.KeepExisting, ct: ct);
                count++;
            }
            catch (AlreadyDecidedException)
            {
            }
        }

        return count;
    }

    /// <summary>Processes a file again from the beginning.</summary>
    public async Task RetryAsync(int fileId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        MatchingPipeline.SetStatus(file, FileStatus.Queued, null);
        file.SelectedCandidateKey = null;
        file.Decision = DecisionSource.None;
        file.AiDecision = null;
        file.AiCandidateCheck = null;
        file.Duplicates = [];
        file.DuplicateDecision = null;
        file.ReplaceLibraryPath = null;
        file.CompletenessWarning = null;
        file.CompletenessAccepted = false;
        MatchingPipeline.AddEvent(file, "Erneute Verarbeitung angestoßen");
        await db.SaveChangesAsync(ct);
        queue.Enqueue(new WorkItem(WorkKind.ProcessGroup, file.GroupId));
        notifier.Notify();
    }

    /// <summary>Moves the file into the trash without filing it.</summary>
    public async Task DiscardAsync(int fileId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstAsync(f => f.Id == fileId, ct);
        var path = storage.InboxPath(file.RelativePath);
        if (File.Exists(path))
            file.TrashPath = storage.MoveToTrash(path, file.RelativePath);
        MatchingPipeline.SetStatus(file, FileStatus.Discarded, "Verworfen");
        MatchingPipeline.AddEvent(file, "Verworfen (in den Papierkorb verschoben)");
        await db.SaveChangesAsync(ct);
        notifier.Notify();
    }

    private static void Approve(TrackFile file, string message)
    {
        // Settled, or found again when the file is written.
        file.CompletenessWarning = null;
        MatchingPipeline.SetStatus(file, FileStatus.Approved, "Freigegeben – wird gleich einsortiert");
        MatchingPipeline.AddEvent(file, message);
    }
}

/// <summary>Manual tags for files of which some no longer wait for a decision (or are gone).</summary>
public sealed class NoLongerOpenException() : InvalidOperationException("Nicht mehr alle Dateien warten auf eine Entscheidung");

/// <summary>A duplicate decision for a file that is no longer an open duplicate.</summary>
public sealed class AlreadyDecidedException() : InvalidOperationException("Diese Datei wurde bereits entschieden");
