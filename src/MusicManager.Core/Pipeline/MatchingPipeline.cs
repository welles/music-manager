using System.Text.RegularExpressions;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using MusicManager.Core.Ai;
using MusicManager.Core.Configuration;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Core.Pipeline;

/// <summary>
/// The processing pipeline: pre-cleaning → fingerprint/AcoustID → MusicBrainz → release scoring
/// → (AI) decision → tag building → conversion → filing into the library.
/// </summary>
public sealed partial class MatchingPipeline(
    IDbContextFactory<AppDbContext> dbFactory,
    SettingsService settingsService,
    Storage storage,
    AudioTools audio,
    AcoustIdClient acoustId,
    MusicBrainzService musicBrainz,
    GenreService genres,
    AnalyzerClient analyzer,
    CoverArtService coverArt,
    AiService ai,
    ExternalSourceService external,
    DuplicateDetector duplicates,
    SameAudioChecker sameAudio,
    CompletenessService completeness,
    LibraryIndexer libraryIndexer,
    AlbumCoverService albumCovers,
    PipelineNotifier notifier,
    WorkQueue queue,
    ILogger<MatchingPipeline> logger)
{
    private const int MaxTransientRetries = 5;
    private static readonly TimeSpan TransientRetryDelay = TimeSpan.FromMinutes(1);
    private readonly System.Collections.Concurrent.ConcurrentDictionary<int, int> _transientRetries = new();

    // =====================================================================================
    // Group processing
    // =====================================================================================

    public async Task ProcessGroupAsync(int groupId, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var group = await db.Groups.Include(g => g.Files).FirstOrDefaultAsync(g => g.Id == groupId, ct);
        if (group == null) return;

        var files = group.Files.Where(f => f.Status == FileStatus.Queued).OrderBy(f => f.RelativePath).ToList();
        if (files.Count == 0) return;

        var settings = await settingsService.GetAsync(ct);
        var profiles = await settingsService.GetSourceProfilesAsync(ct);
        var profile = profiles.FirstOrDefault(p => p.Name == group.SourceProfile);

        // Phase 1: analyze and identify every file.
        var recordings = new Dictionary<int, List<RecordingMatch>>();
        var assignedByTags = new HashSet<int>();
        foreach (var file in files)
        {
            try
            {
                SetStatus(file, FileStatus.Processing, null);
                await db.SaveChangesAsync(ct);
                await StepAsync(file, "Audio und Tags werden gelesen", ct);
                var identification = await AnalyzeAsync(file, profile, settings, ct);
                recordings[file.Id] = identification.Recordings;
                if (identification.AssignedByTags) assignedByTags.Add(file.Id);
                // The decision needs the whole group as context: the file waits for the others.
                SetStatus(file, FileStatus.Analyzed, files.Count > 1
                    ? $"Analysiert – wartet, bis alle {files.Count} Dateien der Gruppe analysiert sind"
                    : "Analysiert – wird gleich bewertet");
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                Fail(file, ex);
            }

            await db.SaveChangesAsync(ct);
            notifier.Notify();
        }

        // Files of the group that were matched earlier also count as context.
        var groupFileNames = group.Files.Select(f => f.FileName).ToList();
        var earlier = group.Files.Where(f => !recordings.ContainsKey(f.Id) && f.Candidates.Count > 0)
            .Select(f => CandidatesAsRecordings(f.Candidates)).ToList();

        // Phase 2: score releases with group context and decide.
        foreach (var file in files.Where(f => f.Status == FileStatus.Analyzed))
        {
            SetStatus(file, FileStatus.Processing, null);
            await db.SaveChangesAsync(ct);
            var recs = recordings.GetValueOrDefault(file.Id) ?? [];
            if (recs.Count == 0)
            {
                await HandleNotInMusicBrainzAsync(file, settings, ct);
                await db.SaveChangesAsync(ct);
                notifier.Notify();
                continue;
            }

            try
            {
                await StepAsync(file, "Releases werden bewertet", ct);
                var context = GroupContext.From(recordings.Where(r => r.Key != file.Id).Select(r => r.Value).Concat(earlier));
                var result = ReleaseScorer.Score(file.CleanedTags ?? new TagSet(), file.DurationSeconds, recs, context, settings);

                // A weak or wrong MusicBrainz match (e.g. a fingerprint linked to a remix) must not hide the
                // song on Spotify/Deezer: search there too, their ISRC may also lead to the right recording.
                if (ShouldSearchExternally(assignedByTags.Contains(file.Id), result, file))
                {
                    var more = await ExternalSearchForUncertainAsync(file, recs, settings, ct);
                    if (more.Count > 0)
                    {
                        recs = [.. recs, .. more];
                        recordings[file.Id] = recs;
                        result = ReleaseScorer.Score(file.CleanedTags ?? new TagSet(), file.DurationSeconds, recs, context, settings);
                    }

                    await StepAsync(file, "Releases werden bewertet", ct);
                }

                file.Candidates = result.Candidates.Take(40).ToList();
                AddEvent(file, $"{result.Candidates.Count} Release-Kandidaten bewertet: {result.Reason}");

                if (assignedByTags.Contains(file.Id) && result.Best != null)
                {
                    // Already assigned (e.g. by Picard): use the tagged release, the rest of the pipeline still runs.
                    file.SelectedCandidateKey = result.Best.Key;
                    file.Decision = DecisionSource.Automatic;
                    AddEvent(file, "Direkt über die MusicBrainz-Tags der Datei zugeordnet");
                }
                else if (result.IsCertain)
                {
                    file.SelectedCandidateKey = result.Best!.Key;
                    file.Decision = DecisionSource.Automatic;
                }
                else
                {
                    await DecideWithAiAsync(file, groupFileNames, result, settings, ct);
                }

                if (file.SelectedCandidateKey != null)
                {
                    await StepAsync(file, "Tags werden erzeugt (Release, Genres, Übersetzungen)", ct);
                    await BuildFinalTagsAsync(file, file.SelectedCandidate!, settings, ct);
                    if (settings.AutoFileConfidentMatches)
                        SetStatus(file, FileStatus.Approved, files.Count > 1
                            ? "Tags fertig – wird einsortiert, sobald die ganze Gruppe bewertet ist"
                            : "Tags fertig – wird gleich einsortiert");
                    else
                        SetStatus(file, FileStatus.NeedsReview, "Vorschau: bitte Tags bestätigen (automatisches Einsortieren ist aus)");
                }
                else if (file.Status == FileStatus.Processing)
                {
                    SetStatus(file, FileStatus.NeedsReview, result.Reason);
                }

                if (file.Status == FileStatus.NeedsReview)
                    await CheckCandidateWithAiAsync(file, settings, ct);
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                Fail(file, ex);
            }

            await db.SaveChangesAsync(ct);
            notifier.Notify();
        }

        group.ProcessedAt = DateTimeOffset.UtcNow;
        await db.SaveChangesAsync(ct);

        // Phase 3: write approved files.
        foreach (var file in files.Where(f => f.Status == FileStatus.Approved))
            await WriteAndFileAsync(db, file, ct);

        notifier.SetActivity(null);
    }

    private async Task<Identification> AnalyzeAsync(TrackFile file, SourceProfile? profile, AppSettings settings, CancellationToken ct)
    {
        var path = storage.InboxPath(file.RelativePath);
        if (!File.Exists(path))
            throw new FileNotFoundException("Datei ist nicht mehr im Eingang vorhanden", path);

        var info = await audio.ProbeAsync(path, ct);
        var fi = new FileInfo(path);
        file.Codec = info.Codec;
        file.DurationSeconds = info.DurationSeconds;
        file.BitrateKbps = info.BitrateKbps;
        file.FileSize = fi.Length;
        file.FileModifiedUtc = fi.LastWriteTimeUtc;
        if (info.Codec == null)
            throw new InvalidOperationException("Keine Audiospur gefunden");

        // Tags and pre-cleaning.
        file.OriginalTags = TagIo.Read(path);
        file.OriginalFields = TagFields.Read(path);
        var cleaned = PreCleaner.Clean(file.OriginalTags, file.FileName, profile);
        file.CleanedTags = cleaned.Tags;
        file.CleanupSource = "rules";
        foreach (var change in cleaned.Changes)
            AddEvent(file, change);

        var useAi = ai.IsConfigured && (settings.AiCleanupMode == AiCleanupMode.Always
                                        || (settings.AiCleanupMode == AiCleanupMode.WhenMessy && cleaned.LooksMessy));
        if (useAi)
        {
            try
            {
                await StepAsync(file, "KI bereinigt die Tags", ct);
                var suggestion = await ai.CleanupTagsAsync(file.FileName, file.OriginalTags, cleaned.Tags, settings, ct);
                if (suggestion != null)
                {
                    file.AiSuggestion = suggestion;
                    if (suggestion.Confidence >= 0.6 && suggestion.Title != null && suggestion.Artist != null)
                    {
                        var t = cleaned.Tags.Clone();
                        t.Title = suggestion.Title;
                        t.Artist = suggestion.Artist;
                        t.Artists = suggestion.Artists;
                        t.Album ??= suggestion.Album;
                        file.CleanedTags = t;
                        file.CleanupSource = "ai";
                    }

                    AddEvent(file, $"KI-Bereinigung ({suggestion.Confidence:P0}): {suggestion.Notes}");
                }
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                AddEvent(file, $"KI-Bereinigung fehlgeschlagen: {ex.Message}", EventLevel.Warning);
            }
        }

        return await IdentifyAsync(file, path, settings, ct);
    }

    private sealed record Identification(List<RecordingMatch> Recordings, bool AssignedByTags);

    /// <summary>
    /// Recording lookup: existing MusicBrainz tags → AcoustID fingerprint → MusicBrainz text search.
    /// Files that already carry recording and release IDs are assigned to that release directly.
    /// </summary>
    private async Task<Identification> IdentifyAsync(TrackFile file, string path, AppSettings settings, CancellationToken ct)
    {
        var ids = new List<(string Id, double Score, string Source)>();
        file.AcoustId = file.OriginalTags?.AcoustId;
        var hasTaggedRecording = Guid.TryParse(file.OriginalTags?.MbRecordingId, out var taggedRecording);

        // Fingerprint whenever the recording is unknown or the file has no AcoustID yet
        // (already assigned files still get their AcoustID).
        AcoustIdResult? lookup = null;
        if (acoustId.IsConfigured && (!hasTaggedRecording || file.AcoustId == null))
            lookup = await LookupAcoustIdAsync(file, path, settings, ct);
        else if (!acoustId.IsConfigured)
            AddEvent(file, "AcoustID-API-Key fehlt – kein Fingerabdruck-Abgleich", EventLevel.Warning);

        if (hasTaggedRecording)
        {
            try
            {
                await StepAsync(file, "MusicBrainz-IDs aus den Tags werden geprüft", ct);
                var rec = await musicBrainz.GetRecordingAsync(taggedRecording.ToString(), 1.0, "tag", ct);
                var taggedRelease = Guid.TryParse(file.OriginalTags?.MbReleaseId, out var rel) ? rel.ToString() : null;
                var onRelease = rec.Releases.Where(r => r.ReleaseId == taggedRelease).ToList();
                if (onRelease.Count == 0 && taggedRelease != null)
                {
                    // Not in the release list (very popular recording): check the tagged release itself.
                    var release = await musicBrainz.GetReleaseAsync(taggedRelease, ct);
                    if (TagBuilder.FindTrack(release, rec.RecordingId) is var (medium, track))
                    {
                        onRelease.Add(new ReleaseAppearance
                        {
                            ReleaseId = release.ReleaseId, Title = release.Title, ReleaseGroupId = release.ReleaseGroupId,
                            PrimaryType = release.PrimaryType, SecondaryTypes = release.SecondaryTypes, Status = release.Status,
                            Country = release.Country, Date = release.Date, ArtistString = CreditFormatter.Join(release.Credits),
                            Formats = release.Media.Select(m => m.Format).OfType<string>().Distinct().ToList(),
                            TrackPosition = track.Position, TrackCount = medium.Tracks.Count, MediumPosition = medium.Position,
                        });
                    }
                }

                if (onRelease.Count > 0 && !rec.IsVideo)
                {
                    AddEvent(file, $"MusicBrainz-Tags gefunden: Recording \"{rec.Title}\" auf Release \"{onRelease[0].Title}\"");
                    file.AcoustId ??= lookup?.BestAcoustId(rec.RecordingId, settings.AcoustIdMinScore);
                    return new Identification([WithReleases(rec, onRelease)], true);
                }

                AddEvent(file, taggedRelease == null
                    ? "MusicBrainz-Recording-ID gefunden, Release wird bewertet"
                    : "Getaggtes Release enthält das Recording nicht – Release wird neu bewertet", EventLevel.Info);
                ids.Add((rec.RecordingId, 1.0, "tag"));
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                AddEvent(file, $"MusicBrainz-ID aus den Tags ungültig ({ex.Message}) – normale Erkennung", EventLevel.Warning);
            }
        }

        if (ids.Count == 0 && lookup != null)
        {
            var matches = lookup.Matches;
            var usable = matches.Where(m => m.Score >= settings.AcoustIdMinScore).ToList();
            AddEvent(file, matches.Count == 0
                ? "AcoustID: kein Recording verknüpft"
                : $"AcoustID: {matches.Count} Recordings, {usable.Count} über Schwellwert (bester Score {matches[0].Score:P0})");
            ids.AddRange(usable.Select(m => (m.RecordingId, m.Score, "acoustid")));
        }

        file.AcoustId ??= lookup?.BestAcoustId(ids.Select(i => i.Id).FirstOrDefault(), settings.AcoustIdMinScore);

        // Spotify/Deezer/YouTube links in the tags: exact track, its ISRC may lead to MusicBrainz (not YouTube: no ISRC).
        file.ExternalMatches = [];
        if (ids.Count == 0)
        {
            if (file.OriginalFields.Count > 0) await StepAsync(file, "Spotify-/Deezer-/YouTube-Links aus den Tags werden geprüft", ct);
            var (linked, messages) = await external.FromLinksAsync(file.OriginalFields, file.OriginalTags, settings, ct);
            foreach (var message in messages) AddEvent(file, message);
            file.ExternalMatches.AddRange(linked);
            ids.AddRange(await RecordingsByIsrcAsync(file, linked, ct));
        }

        var tags = file.CleanedTags!;
        // Without an artist the text search only produces noise (e.g. "track03" from the file name).
        if (ids.Count == 0 && !string.IsNullOrWhiteSpace(tags.Title) && string.IsNullOrWhiteSpace(tags.Artists.FirstOrDefault() ?? tags.Artist))
            AddEvent(file, "Kein Künstler bekannt – MusicBrainz-Textsuche übersprungen");
        else if (ids.Count == 0 && !string.IsNullOrWhiteSpace(tags.Title))
        {
            await StepAsync(file, "Textsuche in MusicBrainz", ct);
            var artist = tags.Artists.FirstOrDefault() ?? tags.Artist;

            // With an album tag first search on that album, then without.
            var usable = new List<RecordingSearchHit>();
            foreach (var album in new[] { tags.Album, null }.Distinct())
            {
                if (album == null && usable.Count > 0) break;
                var results = await musicBrainz.SearchRecordingsAsync(artist, tags.Title, album, 50, ct);
                usable = results
                    .Where(r => r.Score >= settings.TextSearchMinScore && !r.IsVideo)
                    .Where(r => TextUtil.Similarity(tags.Title, r.Title) >= 0.7)
                    .Where(r => LengthFits(file.DurationSeconds, r.LengthSeconds))
                    .OrderByDescending(r => r.Score)
                    .ThenByDescending(r => r.ReleaseCount)
                    .ThenBy(r => file.DurationSeconds is { } d && r.LengthSeconds is { } l ? Math.Abs(d - l) : 999)
                    .ToList();
                AddEvent(file, $"MusicBrainz-Textsuche \"{artist} – {tags.Title}\"{(album != null ? $" auf \"{album}\"" : "")}: " +
                               $"{results.Count} Treffer, {usable.Count} passend (Titel, Länge, kein Video)");
            }

            ids.AddRange(usable.Select(r => (r.RecordingId, r.Score / 100.0, "search")));
        }

        var recordings = new List<RecordingMatch>();
        var lookups = ids.DistinctBy(i => i.Id).Take(settings.MaxRecordingsPerFile).ToList();
        foreach (var (index, (id, score, source)) in lookups.Index())
        {
            await StepAsync(file, lookups.Count > 1 ? $"MusicBrainz-Abfrage ({index + 1}/{lookups.Count})" : "MusicBrainz-Abfrage", ct);
            var rec = await musicBrainz.GetRecordingAsync(id, score, source, ct);

            if (rec.IsVideo)
            {
                AddEvent(file, $"Recording {rec.Title} ist ein Video – ignoriert");
                continue;
            }

            if (rec.Releases.Count > 0)
                recordings.Add(rec);
        }

        if (recordings.Count == 0 && !HasLinkedTrack(file))
            recordings = await ExternalSearchAsync(file, settings, ct);

        return new Identification(recordings, false);
    }

    private async Task<AcoustIdResult?> LookupAcoustIdAsync(TrackFile file, string path, AppSettings settings, CancellationToken ct)
    {
        await StepAsync(file, "Fingerabdruck wird berechnet", ct);
        var fp = await audio.FingerprintAsync(path, ct);
        if (fp == null)
        {
            AddEvent(file, "Fingerabdruck konnte nicht berechnet werden", EventLevel.Warning);
            return null;
        }

        try
        {
            await StepAsync(file, "AcoustID-Abfrage", ct);
            var result = await acoustId.LookupAsync(fp, ct);
            if (result.Tracks.Count == 0)
                AddEvent(file, "AcoustID: Fingerabdruck unbekannt");
            return result;
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            // AcoustID problems (invalid key, outage) must not stop the file – fall back to text search.
            AddEvent(file, $"AcoustID-Abfrage fehlgeschlagen, weiter mit Textsuche: {ex.Message}", EventLevel.Warning);
            return null;
        }
    }

    private static RecordingMatch WithReleases(RecordingMatch r, List<ReleaseAppearance> releases) => new()
    {
        RecordingId = r.RecordingId, Title = r.Title, Credits = r.Credits, LengthSeconds = r.LengthSeconds,
        MatchScore = r.MatchScore, Source = r.Source, IsVideo = r.IsVideo, Releases = releases,
    };

    /// <summary>Searches Spotify/Deezer; a confident hit with an ISRC is looked up in MusicBrainz again.</summary>
    private async Task<List<RecordingMatch>> ExternalSearchAsync(TrackFile file, AppSettings settings, CancellationToken ct)
    {
        await StepAsync(file, "Suche bei Spotify und Deezer", ct);
        var (found, messages) = await external.SearchAsync(file.CleanedTags!, file.DurationSeconds, settings, ct);
        foreach (var message in messages) AddEvent(file, message);
        file.ExternalMatches.AddRange(found);

        var recordings = new List<RecordingMatch>();
        foreach (var (id, score, source) in await RecordingsByIsrcAsync(file, found.Where(m => m.Score >= 0.9), ct))
        {
            var rec = await musicBrainz.GetRecordingAsync(id, score, source, ct);
            if (!rec.IsVideo && rec.Releases.Count > 0) recordings.Add(rec);
        }

        return recordings;
    }

    /// <summary>
    /// Whether an uncertain file also gets the Spotify/Deezer search: not when its MusicBrainz tags assigned it,
    /// the scoring is certain, or it already has a Spotify/Deezer track (from a link in its tags).
    /// </summary>
    internal static bool ShouldSearchExternally(bool assignedByTags, ScoreResult result, TrackFile file) =>
        !assignedByTags && !result.IsCertain && !HasLinkedTrack(file);

    /// <summary>
    /// A Spotify/Deezer track is already known. A YouTube video does not count: it is only how the uploader described it,
    /// so Spotify and Deezer are still asked – their data is better.
    /// </summary>
    internal static bool HasLinkedTrack(TrackFile file) => file.ExternalMatches.Any(m => m.Source != "youtube");

    /// <summary>Recordings of <paramref name="found"/> not among <paramref name="known"/> (each once).</summary>
    internal static List<RecordingMatch> NewRecordings(IEnumerable<RecordingMatch> found, IEnumerable<RecordingMatch> known)
    {
        var ids = known.Select(k => k.RecordingId).ToHashSet(StringComparer.OrdinalIgnoreCase);
        return found.Where(r => ids.Add(r.RecordingId)).ToList();
    }

    /// <summary>
    /// Spotify/Deezer search for a file whose MusicBrainz candidates are uncertain. The hits become suggestions
    /// in the review; recordings found through their ISRC that are not among <paramref name="known"/> are returned.
    /// </summary>
    private async Task<List<RecordingMatch>> ExternalSearchForUncertainAsync(TrackFile file, List<RecordingMatch> known, AppSettings settings,
        CancellationToken ct)
    {
        try
        {
            AddEvent(file, "MusicBrainz-Kandidaten unsicher – suche zusätzlich bei Spotify und Deezer");
            var added = NewRecordings(await ExternalSearchAsync(file, settings, ct), known);
            if (added.Count > 0)
                AddEvent(file, $"{added.Count} weitere MusicBrainz-Recording(s) über die ISRC gefunden");
            return added;
        }
        // MusicBrainz busy (ISRC lookup): let Fail queue the group again instead of deciding without the recording.
        catch (Exception ex) when (!ct.IsCancellationRequested && !MusicBrainzService.IsTransient(ex))
        {
            // The MusicBrainz candidates are still there: the file goes on without the extra suggestions.
            AddEvent(file, $"Zusätzliche Suche bei Spotify/Deezer fehlgeschlagen: {ex.Message}", EventLevel.Warning);
            return [];
        }
    }

    /// <summary>MusicBrainz recordings carrying the ISRC of external matches.</summary>
    private async Task<List<(string Id, double Score, string Source)>> RecordingsByIsrcAsync(TrackFile file, IEnumerable<ExternalMatch> matches,
        CancellationToken ct)
    {
        var result = new List<(string, double, string)>();
        foreach (var m in matches.Where(m => !string.IsNullOrWhiteSpace(m.Isrc)).DistinctBy(m => m.Isrc).Take(3))
        {
            var ids = await musicBrainz.SearchIsrcAsync(m.Isrc!, ct);
            if (ids.Count == 0) continue;
            AddEvent(file, $"ISRC {m.Isrc} aus {SourceName(m.Source)} in MusicBrainz gefunden ({ids.Count} Recording(s))");
            result.AddRange(ids.Select(id => (id, 0.95, "isrc")));
        }

        return result;
    }

    public static string SourceName(string source) => source switch
    {
        "spotify" => "Spotify",
        "deezer" => "Deezer",
        "youtube" => "YouTube",
        _ => source,
    };

    /// <summary>Text search hits must roughly match the file duration (unknown lengths are accepted).</summary>
    private static bool LengthFits(double? file, double? recording) =>
        file == null || recording == null || Math.Abs(file.Value - recording.Value) <= 10;

    private async Task HandleNotInMusicBrainzAsync(TrackFile file, AppSettings settings, CancellationToken ct)
    {
        // The AI suggestion is only needed when no source delivered a usable match.
        if (settings.AiSuggestForUnknown && ai.IsConfigured && file.AiSuggestion == null && file.ExternalMatches.Count == 0)
        {
            try
            {
                await StepAsync(file, "KI schlägt Tags vor", ct);
                file.AiSuggestion = await ai.CleanupTagsAsync(file.FileName, file.OriginalTags ?? new TagSet(), file.CleanedTags ?? new TagSet(), settings, ct);
                if (file.AiSuggestion != null)
                    AddEvent(file, $"KI-Vorschlag für manuelles Taggen: {file.AiSuggestion.Artist} – {file.AiSuggestion.Title}");
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                AddEvent(file, $"KI-Vorschlag fehlgeschlagen: {ex.Message}", EventLevel.Warning);
            }
        }

        // Last, so the step texts above do not overwrite the reason.
        SetStatus(file, FileStatus.NotInMusicBrainz, file.ExternalMatches.Count > 0
            ? $"Nicht in MusicBrainz – {file.ExternalMatches.Count} Vorschläge aus {string.Join(" und ", file.ExternalMatches.Select(m => SourceName(m.Source)).Distinct())}"
            : "Weder Fingerabdruck noch Textsuche haben einen MusicBrainz-Eintrag gefunden");
    }

    private async Task DecideWithAiAsync(TrackFile file, List<string> groupFileNames, ScoreResult result, AppSettings settings, CancellationToken ct)
    {
        if (!settings.AiDecisionEnabled || !ai.IsConfigured) return;

        await StepAsync(file, "KI wählt das Release", ct);
        try
        {
            var decision = await ai.DecideReleaseAsync(file, groupFileNames, result.Candidates, settings, ct);
            if (decision == null) return;

            file.AiDecision = decision;
            if (decision.Accepted)
            {
                file.SelectedCandidateKey = $"{decision.RecordingId}/{decision.ReleaseId}";
                file.Decision = DecisionSource.Ai;
                AddEvent(file, $"KI hat entschieden ({decision.Confidence:P0}): {decision.Reasoning}");
            }
            else
            {
                AddEvent(file, $"KI unsicher ({decision.Decision}, {decision.Confidence:P0}): {decision.Reasoning}");
                SetStatus(file, FileStatus.NeedsReview, $"{result.Reason}; KI: {decision.Reasoning}");
            }
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            AddEvent(file, $"KI-Entscheidung fehlgeschlagen: {ex.Message}", EventLevel.Warning);
        }
    }

    /// <summary>
    /// True when a file waiting for review needs the AI's yes/no on its best candidate: it has candidates, none chosen yet,
    /// and no answer for exactly that candidate (a new best candidate after a retry is asked again).
    /// </summary>
    public bool NeedsCandidateCheck(TrackFile file, AppSettings settings) =>
        settings.AiDecisionEnabled && ai.IsConfigured
        && file.Status == FileStatus.NeedsReview
        // Held back as cut short: its tags are decided already.
        && file.CompletenessWarning == null
        && file.SelectedCandidateKey == null
        && file.Candidates.FirstOrDefault() is { } best
        && !(file.AiCandidateCheck is { } c && c.ReleaseId == best.Release.ReleaseId && c.RecordingId == best.RecordingId);

    /// <summary>
    /// The AI's yes/no on the best candidate of a file that stays in the review queue, stored for the button
    /// "MusicBrainz ab … Punkten" (it takes only candidates with a yes). A failure leaves no answer: the next start asks again.
    /// </summary>
    /// <returns>False when the AI was asked but gave no answer (error, refusal).</returns>
    public async Task<bool> CheckCandidateWithAiAsync(TrackFile file, AppSettings settings, CancellationToken ct, bool background = false)
    {
        if (!NeedsCandidateCheck(file, settings)) return true;

        var best = file.Candidates[0];
        // Only in the activity: the status reason stays why the file waits (the AI is shown it, too). The check of the
        // existing queue runs beside the worker and must not overwrite (or clear) the worker's step.
        var activity = $"KI prüft den besten Kandidaten: {file.FileName}";
        if (background) notifier.SetCheckActivity(activity);
        else notifier.SetActivity(activity);
        try
        {
            var check = await ai.ConfirmCandidateAsync(file, best, settings, ct);
            if (check == null) return false;
            file.AiCandidateCheck = check;
            AddEvent(file, $"KI-Vorprüfung von \"{best.RecordingArtist} – {best.RecordingTitle}\" ({best.Release.Title}): " +
                           $"{(check.Accepted ? "passt" : "passt nicht")} – {check.Reasoning}");
            return true;
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            // The start-up pass only logs: a dead key would otherwise add a warning to every queued file on every start.
            if (background) logger.LogWarning(ex, "AI check of {File} failed", file.FileName);
            else AddEvent(file, $"KI-Vorprüfung fehlgeschlagen: {ex.Message}", EventLevel.Warning);
            return false;
        }
    }

    /// <summary>
    /// The AI check for a file already in the queue (files from before the check existed, or whose check failed). Runs beside
    /// the pipeline worker (<see cref="CandidateCheckService"/>): it only stores the answer and touches no file on disk.
    /// </summary>
    /// <returns>False when the AI gave no answer.</returns>
    public async Task<bool> CheckCandidateAsync(int fileId, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstOrDefaultAsync(f => f.Id == fileId, ct);
        var settings = await settingsService.GetAsync(ct);
        if (file == null || !NeedsCandidateCheck(file, settings)) return true;
        var best = file.Candidates[0].Key;
        if (!await CheckCandidateWithAiAsync(file, settings, ct, background: true)) return false;

        // Changed during the AI call (retried, reprocessed, decided): the answer belongs to a state that is gone.
        var now = await db.Files.AsNoTracking().FirstOrDefaultAsync(f => f.Id == fileId, ct);
        if (now == null || now.Status != FileStatus.NeedsReview || now.AiCandidateCheck != null
            || now.Candidates.FirstOrDefault()?.Key != best)
            return true;

        // Only the answer and the event are saved: nothing else of the file is touched.
        await db.SaveChangesAsync(ct);
        notifier.Notify();
        return true;
    }

    /// <summary>Files in the review queue still without the AI's answer on their best candidate (checked again on every start).</summary>
    public async Task<List<int>> PendingCandidateChecksAsync(CancellationToken ct)
    {
        var settings = await settingsService.GetAsync(ct);
        if (!settings.AiDecisionEnabled || !ai.IsConfigured) return [];
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var open = await db.Files.AsNoTracking()
            .Where(f => f.Status == FileStatus.NeedsReview).ToListAsync(ct);
        return open.Where(f => NeedsCandidateCheck(f, settings)).Select(f => f.Id).ToList();
    }

    private static List<RecordingMatch> CandidatesAsRecordings(IEnumerable<ReleaseCandidate> candidates) =>
        candidates.GroupBy(c => c.RecordingId).Select(g => new RecordingMatch
        {
            RecordingId = g.Key,
            Title = g.First().RecordingTitle,
            Releases = g.Select(c => c.Release).ToList(),
        }).ToList();

    // =====================================================================================
    // Tag building
    // =====================================================================================

    /// <summary>Fetches the full release and builds the final tags and target path for a candidate.</summary>
    public async Task BuildFinalTagsAsync(TrackFile file, ReleaseCandidate candidate, AppSettings settings, CancellationToken ct)
    {
        var (tags, genreResult) = await BuildReleaseTagsCoreAsync(candidate.Release.ReleaseId, candidate.RecordingId, file.CleanedTags, settings, ct,
            await AudioGenresOfAsync(file, ct));
        file.FinalTags = tags;
        file.FinalTags.AcoustId = file.AcoustId;
        AddGenreEvent(file, genreResult);
        await TranslateForeignTitlesAsync(file, settings, ct);
        file.TargetPath = PathBuilder.Build(file.FinalTags);
        file.ManuallyTagged = false;
        AddEvent(file, $"Release gewählt: {file.FinalTags.Album} ({file.FinalTags.Date}, {file.FinalTags.ReleaseCountry}) → {file.TargetPath}");
    }

    /// <summary>
    /// Tags for a recording on a MusicBrainz release with all rules (credits, translation of artist
    /// names, genres, additional artists from <paramref name="source"/>). Used for new files and re-tagging.
    /// </summary>
    /// <param name="audioGenres">Genres from the audio analysis, asked only when no other source has genres.</param>
    public async Task<TagSet> BuildReleaseTagsAsync(string releaseId, string recordingId, TagSet? source, AppSettings settings, CancellationToken ct,
        Func<CancellationToken, Task<IReadOnlyList<AudioGenre>?>>? audioGenres = null) =>
        (await BuildReleaseTagsCoreAsync(releaseId, recordingId, source, settings, ct, audioGenres)).Tags;

    /// <summary>
    /// Genres of the file's audio from the analyzer service: the file in the inbox, or for a song already filed (rebooked)
    /// its library file. Null without a service or a file. Resolved before the file's tags change, which find it in the
    /// library.
    /// </summary>
    private async Task<Func<CancellationToken, Task<IReadOnlyList<AudioGenre>?>>?> AudioGenresOfAsync(TrackFile file, CancellationToken ct)
    {
        if (!analyzer.Enabled) return null;
        var path = storage.InboxPath(file.RelativePath);
        if (!File.Exists(path))
        {
            if (await FindInLibraryAsync(file, ct) is not { } filed) return null;
            path = storage.LibraryPath(filed);
        }

        return c => AnalyzeCachedAsync(path, c);
    }

    // Genres of files analyzed for their tags, by path, size and time: previews and choosing a candidate of the same file
    // do not upload and analyze it again. Small; cleared when it grows.
    private readonly System.Collections.Concurrent.ConcurrentDictionary<(string, long, DateTime), IReadOnlyList<AudioGenre>> _audioGenres = new();

    private DateTime _analyzerUnavailableUntil;

    private async Task<IReadOnlyList<AudioGenre>?> AnalyzeCachedAsync(string path, CancellationToken ct)
    {
        var info = new FileInfo(path);
        var key = (path, info.Exists ? info.Length : -1, info.Exists ? info.LastWriteTimeUtc : default);
        if (_audioGenres.TryGetValue(key, out var cached)) return cached;
        // Recently unavailable: tagging goes on without waiting for it again.
        if (DateTime.UtcNow < _analyzerUnavailableUntil)
            throw new InvalidOperationException("Audioanalyse gerade nicht verfügbar");

        IReadOnlyList<AudioGenre> genres;
        try
        {
            // Tagging (the pipeline, a click in the review) waits at most a minute, also behind the background pass.
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromMinutes(1));
            genres = (await analyzer.AnalyzeAsync(path, timeout.Token)).Genres;
        }
        catch (AnalyzerFileException)
        {
            // Undecodable: remembered as "no genres", so previews of the same file do not upload it again.
            _audioGenres[key] = [];
            throw;
        }
        // The service cannot be reached (connection lost or refused, and the file itself is readable): the next files do not
        // wait for it again. An error answer for one file says nothing about the others, the next file is asked again.
        catch (Exception ex) when ((ex is HttpRequestException { StatusCode: null } or System.Net.Http.HttpIOException) && !ct.IsCancellationRequested
                                   && AudioAnalysisService.Readable(path))
        {
            _analyzerUnavailableUntil = DateTime.UtcNow.AddMinutes(5);
            throw;
        }
        // No answer within the minute (hung, or busy with a long song): a shorter pause, so the next files do not wait a minute each.
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            _analyzerUnavailableUntil = DateTime.UtcNow.AddMinutes(2);
            throw;
        }

        if (_audioGenres.Count >= 200) _audioGenres.Clear();
        _audioGenres[key] = genres;
        return genres;
    }

    private async Task<(TagSet Tags, GenreService.Result Genres)> BuildReleaseTagsCoreAsync(string releaseId, string recordingId, TagSet? source,
        AppSettings settings, CancellationToken ct, Func<CancellationToken, Task<IReadOnlyList<AudioGenre>?>>? audioGenres = null)
    {
        var release = await musicBrainz.GetReleaseAsync(releaseId, ct);
        var rules = await settingsService.GetArtistRulesAsync(ct);

        var found = TagBuilder.FindTrack(release, recordingId)
                    ?? throw new InvalidOperationException("Recording nicht auf dem gewählten Release gefunden");

        var artists = new Dictionary<string, ArtistInfo>();
        if (!string.IsNullOrWhiteSpace(settings.ArtistLocale) || (settings.UseGenres && settings.UseArtistGenres))
        {
            var ids = found.Track.Credits.Concat(release.Credits).Concat(found.Track.Remixers)
                .Select(c => c.ArtistId).Where(id => Guid.TryParse(id, out _)).Distinct();
            foreach (var id in ids)
                artists[id] = await musicBrainz.GetArtistAsync(id, ct);
        }

        var tags = TagBuilder.Build(release, recordingId, artists, settings, rules);
        tags = TaggingRules.AddSourceArtists(tags, source, rules);

        var artistGenres = found.Track.Credits.Concat(release.Credits).Select(c => c.ArtistId).Distinct()
            .Where(artists.ContainsKey).Select(id => (IReadOnlyDictionary<string, int>)artists[id].Genres).ToList();
        var genre = await genres.ResolveAsync(new GenreService.Request(recordingId, release.Genres, artistGenres,
            tags.Artists.FirstOrDefault() ?? tags.Artist, tags.Title, tags.AlbumArtist, tags.Album, source?.Genres ?? [],
            found.Track.Credits.Select(c => c.ArtistId).ToList(), source?.GenreOrigin, tags.Date?[..Math.Min(4, tags.Date.Length)], AudioGenres: audioGenres), settings, ct);
        tags.Genres = genre.Genres;
        tags.GenreOrigin = genre.Origin;
        return (tags, genre);
    }

    private void AddGenreEvent(TrackFile file, GenreService.Result genre)
    {
        if (file.FinalTags == null) return;
        var text = genre.Genres.Count > 0
            ? $"Genres: {string.Join(", ", genre.Genres)} ({GenreOrigin.Describe(genre.Origin)})"
            : "Keine Genres gefunden";
        if (genre.Note != null) text += $" – {genre.Note}";
        var weak = GenreOrigin.Parse(genre.Origin)?.Confidence is null or GenreConfidence.Low or GenreConfidence.VeryLow;
        AddEvent(file, text, weak ? EventLevel.Warning : EventLevel.Info);
    }

    /// <summary>Title and album in non-Latin script become "English (Original)" (translated by Claude).</summary>
    private async Task TranslateForeignTitlesAsync(TrackFile file, AppSettings settings, CancellationToken ct)
    {
        if (file.FinalTags == null) return;
        var (message, warning) = await TranslateTagsAsync(file.FinalTags, settings, ct);
        if (message != null) AddEvent(file, message, warning ? EventLevel.Warning : EventLevel.Info);
    }

    /// <summary>Title and album in non-Latin script become "English (Original)". Returns a message for the log.</summary>
    public async Task<(string? Message, bool Warning)> TranslateTagsAsync(TagSet t, AppSettings settings, CancellationToken ct)
    {
        if (!settings.TranslateForeignTitles) return (null, false);
        var texts = new[] { t.Title, t.Album }.Where(ForeignTitles.NeedsTranslation).Distinct().Cast<string>().ToList();
        if (texts.Count == 0) return (null, false);
        if (!ai.IsConfigured)
            return ("Nicht-lateinischer Titel – Übersetzung braucht einen Anthropic-API-Key", true);

        try
        {
            var translations = await ai.TranslateAsync(texts, t.Artist, settings, ct);
            if (ForeignTitles.NeedsTranslation(t.Title)) t.Title = ForeignTitles.Combine(t.Title!, translations.GetValueOrDefault(t.Title!));
            if (ForeignTitles.NeedsTranslation(t.Album)) t.Album = ForeignTitles.Combine(t.Album!, translations.GetValueOrDefault(t.Album!));
            return ($"Übersetzt: {string.Join(", ", texts.Select(x => $"\"{x}\" → \"{translations.GetValueOrDefault(x)}\""))}", false);
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            return ($"Übersetzung fehlgeschlagen: {ex.Message}", true);
        }
    }

    /// <summary>Applies the rules to manually entered tags (fallback for files not in MusicBrainz).</summary>
    public async Task BuildManualTagsAsync(TrackFile file, TagSet manual, CancellationToken ct)
    {
        var audioGenres = await AudioGenresOfAsync(file, ct);
        var settings = await settingsService.GetAsync(ct);
        var rules = await settingsService.GetArtistRulesAsync(ct);
        file.FinalTags = TaggingRules.Apply(manual, rules, settings.ConvertPunctuation);
        file.FinalTags.AcoustId = file.AcoustId;

        // Genres given by the source (Deezer, manual input) only get the unified spelling; otherwise the usual fallbacks.
        var t = file.FinalTags;
        if (t.Genres.Count > 0)
        {
            t.Genres = GenreRules.Finish(t.Genres, settings);
            t.GenreOrigin = GenreOrigin.Format(GenreOrigin.Given, GenreConfidence.Medium);
        }
        else if (settings.UseGenres)
        {
            var genre = await genres.ResolveAsync(new GenreService.Request(null, new Dictionary<string, int>(), [],
                t.Artists.FirstOrDefault() ?? t.Artist, t.Title, t.AlbumArtist, t.Album, file.OriginalTags?.Genres ?? [],
                ExistingOrigin: file.OriginalTags?.GenreOrigin, Year: t.Year?.ToString(), AudioGenres: audioGenres), settings, ct);
            t.Genres = genre.Genres;
            t.GenreOrigin = genre.Origin;
            AddGenreEvent(file, genre);
        }
        await TranslateForeignTitlesAsync(file, settings, ct);
        file.TargetPath = PathBuilder.Build(file.FinalTags);
        file.ManuallyTagged = true;
        file.Decision = DecisionSource.ManualTags;
        AddEvent(file, $"Manuell getaggt → {file.TargetPath}");
    }

    // =====================================================================================
    // Writing and filing
    // =====================================================================================

    public async Task WriteFileAsync(int fileId, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.Include(f => f.Group).FirstOrDefaultAsync(f => f.Id == fileId, ct);
        if (file is not { Status: FileStatus.Approved }) return;
        await WriteAndFileAsync(db, file, ct);
        notifier.SetActivity(null);
    }

    private async Task WriteAndFileAsync(AppDbContext db, TrackFile file, CancellationToken ct)
    {
        var settings = await settingsService.GetAsync(ct);
        string? tmp = null;
        try
        {
            if (file.FinalTags == null || file.TargetPath == null)
                throw new InvalidOperationException("Keine Tags zum Schreiben vorhanden");

            var source = storage.InboxPath(file.RelativePath);
            if (!File.Exists(source))
                throw new FileNotFoundException("Datei ist nicht mehr im Eingang vorhanden", source);

            // Convert into the work folder first: the duplicate check compares the file as it would be filed (M4A/AAC like the
            // library files), not the original – a FLAC or MP3 of the same recording otherwise sounds slightly different
            // and looks like the better copy, so it would wait in the duplicate view instead of being discarded.
            tmp = NewWorkPath(file);
            await StepAsync(file, "Audio wird nach M4A umgewandelt", ct);
            var conversion = await ConvertForLibraryAsync(source, tmp, settings, ct);

            // Duplicate check against the library index (unless already decided in the duplicate view).
            await StepAsync(file, "Duplikatprüfung gegen die Bibliothek", ct);
            var fingerprint = (await audio.RawFingerprintAsync(tmp, ct))?.Values;
            if (file.DuplicateDecision == null)
            {
                file.Duplicates = await duplicates.FindAsync(file.FinalTags, file.DurationSeconds, fingerprint, file.TargetPath, ct);
                var dup = file.Duplicates.Where(d => d.Kind == DuplicateKind.Duplicate).ToList();
                if (dup.Count > 0 || File.Exists(storage.LibraryPath(file.TargetPath)))
                {
                    if (dup.Count > 0)
                    {
                        await StepAsync(file, "Audio wird mit der vorhandenen Datei verglichen", ct);
                        file.Duplicates = await sameAudio.CheckAsync(tmp, file.Duplicates, ct);
                        foreach (var m in file.Duplicates.Where(d => d.Kind == DuplicateKind.Duplicate))
                            AddEvent(file, $"Audio-Vergleich mit {m.RelativePath} (nach Umwandlung ins Bibliotheksformat): {m.AudioCheck}");

                        // 100 % the same audio as a library file: nothing to decide, the library file stays.
                        if (DiscardIfIdentical(file, source, await audio.ProbeAsync(tmp, ct)))
                        {
                            // The file is in the trash already: the state has to be saved, not cancelled, and a failing
                            // clean-up of the inbox folder must not turn the discarded file into an error.
                            await db.SaveChangesAsync(CancellationToken.None);
                            try
                            {
                                await FinalizeGroupAsync(db, file.GroupId, ct);
                            }
                            catch (Exception ex) when (ex is not OperationCanceledException)
                            {
                                logger.LogWarning(ex, "Could not clean up the inbox folder of group {Group}", file.GroupId);
                            }

                            notifier.Notify();
                            return;
                        }
                    }

                    var reason = dup.Count > 0 ? $"{dup[0].Reason}: {dup[0].RelativePath}" : $"Zieldatei existiert bereits: {file.TargetPath}";
                    SetStatus(file, FileStatus.Duplicate, $"Mögliches Duplikat – {reason}");
                    AddEvent(file, $"Nicht einsortiert, mögliches Duplikat ({dup.Count} Treffer): {reason}", EventLevel.Warning);
                    await db.SaveChangesAsync(ct);
                    notifier.Notify();
                    return;
                }

                foreach (var other in file.Duplicates.Where(d => d.Kind == DuplicateKind.OtherVersion))
                    AddEvent(file, $"Mögliche andere Version in der Bibliothek: {other.RelativePath} ({other.Reason.TrimStart(' ', '–')})");
            }

            // A broken download must not end up in the library: shorter than the original or an abrupt end waits for the user.
            if (!file.CompletenessAccepted)
            {
                await StepAsync(file, "Prüfung, ob das Lied vollständig ist", ct);
                file.CompletenessWarning = (await completeness.CheckNewAsync(file, tmp, settings, ct))?.Text;
                if (file.CompletenessWarning != null)
                {
                    SetStatus(file, FileStatus.NeedsReview, file.CompletenessWarning);
                    AddEvent(file, $"Nicht einsortiert – {file.CompletenessWarning}", EventLevel.Warning);
                    await db.SaveChangesAsync(ct);
                    notifier.Notify();
                    return;
                }
            }

            // "Keep new" files the new version at its own rule-based path; it takes over the song ID of the replaced
            // file (see the index update below), so plays, favorites and playlists stay with it.
            if (file.DuplicateDecision == DuplicateDecision.KeepBoth)
                file.TargetPath = Path.GetRelativePath(storage.LibraryRoot, Storage.UniquePath(storage.LibraryPath(file.TargetPath)));

            var target = storage.LibraryPath(file.TargetPath);
            if (File.Exists(target) && !(file.DuplicateDecision == DuplicateDecision.KeepNew && file.ReplaceLibraryPath == file.TargetPath))
                throw new InvalidOperationException($"Zieldatei existiert bereits: {file.TargetPath}");

            AddEvent(file, conversion);

            await StepAsync(file, "Cover wird geladen, Tags werden geschrieben", ct);
            var cover = await GetCoverAsync(file, source, settings, ct);
            TagIo.WriteM4a(tmp, file.FinalTags, cover.Embedded, SourceFor(file), await settingsService.GetRulesVersionAsync(ct),
                await MeasureReplayGainAsync(file, tmp, settings, ct));

            await StepAsync(file, "Wird in die Bibliothek einsortiert", ct);
            // Keep the timestamp of the original file.
            File.SetLastWriteTimeUtc(tmp, File.GetLastWriteTimeUtc(source));
            await PlaceInLibraryAsync(file, tmp, fingerprint, ct);
            tmp = null;
            // The same cover in full size as a file in the album folder (once per album). Not cancelled with the
            // pipeline: the song is in the library already and has to reach its final state.
            await albumCovers.EnsureForSongAsync(file.TargetPath, cover.Original, cover.FromArchive ? file.FinalTags.MbReleaseId : null,
                file.FinalTags.MbReleaseGroupId, CancellationToken.None);

            file.TrashPath = storage.MoveToTrash(source, file.RelativePath);
            SetStatus(file, FileStatus.Done, null);
            file.CompletedAt = DateTimeOffset.UtcNow;
            AddEvent(file, $"Einsortiert: {file.TargetPath} (Original im Papierkorb)");
            await db.SaveChangesAsync(ct);

            await FinalizeGroupAsync(db, file.GroupId, ct);
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            Fail(file, ex);
            await db.SaveChangesAsync(ct);
        }
        finally
        {
            if (tmp != null && File.Exists(tmp)) File.Delete(tmp);
            notifier.Notify();
        }
    }

    /// <summary>A new file name in the work folder for the converted file.</summary>
    private string NewWorkPath(TrackFile file)
    {
        Directory.CreateDirectory(storage.WorkRoot);
        return Path.Combine(storage.WorkRoot, $"{file.Id}-{Guid.NewGuid():N}.m4a");
    }

    /// <summary>Converts the file to the library format (M4A/AAC) and returns what was done, in words.</summary>
    private async Task<string> ConvertForLibraryAsync(string source, string converted, AppSettings settings, CancellationToken ct)
    {
        var info = await audio.ProbeAsync(source, ct);
        var remuxed = await audio.ConvertToM4aAsync(source, converted, info.Codec, settings.AacBitrateKbps, info.DurationSeconds, ct,
            AudioTools.HasExactLength(source, info));
        var alreadyM4a = Path.GetExtension(source).ToLowerInvariant() is ".m4a" or ".mp4";
        return (remuxed, alreadyM4a) switch
        {
            (true, true) => "Bereits M4A/AAC – Audio unverändert übernommen, nur Metadaten und Cover neu geschrieben",
            (true, false) => $"AAC aus {Path.GetExtension(source)} ohne Neukodierung in M4A übernommen",
            _ => $"Konvertiert {info.Codec} → AAC {settings.AacBitrateKbps} kbps",
        };
    }

    /// <summary>
    /// Compares an open duplicate once more, as it would be filed (converted to the library format), when it was not compared
    /// that way yet (<see cref="SameAudioChecker.NeedsCheck"/>) – duplicates found before the comparison used the converted
    /// file. 100 % the same audio as a library file: discarded, like a new file in <see cref="WriteAndFileAsync"/>.
    /// </summary>
    public async Task RecheckDuplicateAsync(int fileId, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var file = await db.Files.FirstOrDefaultAsync(f => f.Id == fileId, ct);
        if (file is not { Status: FileStatus.Duplicate } || !SameAudioChecker.NeedsCheck(file)) return;

        var settings = await settingsService.GetAsync(ct);
        var source = storage.InboxPath(file.RelativePath);
        var tmp = NewWorkPath(file);
        try
        {
            AudioInfo? filed = null;
            string? conversionError = null;
            if (File.Exists(source))
            {
                try
                {
                    await ConvertForLibraryAsync(source, tmp, settings, ct);
                    filed = await audio.ProbeAsync(tmp, ct);
                }
                catch (Exception ex) when (ex is not OperationCanceledException)
                {
                    conversionError = ex.Message;
                }
            }

            // Could not convert (work folder full, ffmpeg broken …): the earlier comparison stays, and the next start tries again.
            if (conversionError != null)
            {
                logger.LogWarning("Could not convert {File} for the audio comparison: {Error}", file.RelativePath, conversionError);
                return;
            }

            // filed == null: the inbox file is gone – noted on the matches as not comparable.
            var checkedMatches = await sameAudio.CheckAsync(filed != null ? tmp : null, file.Duplicates, ct);

            // Decided (or found again) while comparing? Then the result is no longer needed.
            await db.Entry(file).ReloadAsync(ct);
            if (file.Status != FileStatus.Duplicate || !SameAudioChecker.NeedsCheck(file)) return;

            file.Duplicates = checkedMatches;
            foreach (var m in file.Duplicates.Where(d => d.Kind == DuplicateKind.Duplicate))
                AddEvent(file, $"Erneuter Audio-Vergleich mit {m.RelativePath} (nach Umwandlung ins Bibliotheksformat): {m.AudioCheck}");

            if (filed != null && DiscardIfIdentical(file, source, filed))
            {
                // In the trash already: saved, not cancelled; a failing clean-up of the inbox folder is only logged.
                await db.SaveChangesAsync(CancellationToken.None);
                try
                {
                    await FinalizeGroupAsync(db, file.GroupId, ct);
                }
                catch (Exception ex) when (ex is not OperationCanceledException)
                {
                    logger.LogWarning(ex, "Could not clean up the inbox folder of group {Group}", file.GroupId);
                }

                return;
            }

            await db.SaveChangesAsync(ct);
        }
        finally
        {
            if (File.Exists(tmp)) File.Delete(tmp);
            notifier.Notify();
        }
    }

    /// <summary>
    /// Loudness of the converted file as ReplayGain values (the audio itself stays as it is). It only refines
    /// playback: when it cannot be measured, the song is filed without it and can be measured later.
    /// </summary>
    private async Task<ReplayGain?> MeasureReplayGainAsync(TrackFile file, string converted, AppSettings settings, CancellationToken ct)
    {
        if (!settings.WriteReplayGain) return null;
        await StepAsync(file, "Lautstärke wird gemessen", ct);
        try
        {
            var replayGain = await audio.MeasureReplayGainAsync(converted, ct);
            AddEvent(file, replayGain != null
                ? $"Lautstärke gemessen: ReplayGain {replayGain.GainText}"
                : "Lautstärke nicht messbar – ohne ReplayGain einsortiert", replayGain != null ? EventLevel.Info : EventLevel.Warning);
            return replayGain;
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            AddEvent(file, $"Lautstärke-Messung fehlgeschlagen: {ex.Message}", EventLevel.Warning);
            return null;
        }
    }

    /// <summary>
    /// Cover of a file: the picture to embed, and for the album folder either the picture in its original
    /// size or the note that it came from the Cover Art Archive (which has a larger one).
    /// </summary>
    private sealed record FileCover(byte[]? Embedded, byte[]? Original = null, bool FromArchive = false);

    /// <summary>
    /// Moves the written file to <see cref="TrackFile.TargetPath"/> and indexes it. "Keep new": the replaced library
    /// file goes to the trash first (the decision can be undone from there) and hands its song ID and added date over,
    /// so plays, favorites and playlists stay with the song; its folder cover follows when it was the last song there.
    /// </summary>
    internal async Task PlaceInLibraryAsync(TrackFile file, string written, uint[]? fingerprint, CancellationToken ct)
    {
        var replaces = file.DuplicateDecision == DuplicateDecision.KeepNew ? file.ReplaceLibraryPath : null;
        if (replaces != null && storage.LibraryPath(replaces) is var replaced && File.Exists(replaced))
        {
            var trashed = storage.MoveToTrash(replaced, Path.Combine("ersetzt", replaces));
            AddEvent(file, $"Vorhandene Datei {replaces} ersetzt (in den Papierkorb: {trashed})");
        }

        Storage.MovePreservingTime(written, storage.LibraryPath(file.TargetPath!));
        if (replaces != null && replaces != file.TargetPath)
        {
            albumCovers.FollowSong(replaces, file.TargetPath!);
            Storage.DeleteEmptyDirectories(Path.GetDirectoryName(storage.LibraryPath(replaces))!, storage.LibraryRoot);
        }

        await libraryIndexer.UpsertAsync(file.TargetPath!, fingerprint, ct, replaces: replaces);
    }

    /// <summary>
    /// Where a filed file is in the library now (relative path), or null when it is gone. Its target path when the song
    /// there is still this one, or – when it was moved since (re-tagging) – the library file with the same MusicBrainz
    /// recording and release.
    /// </summary>
    public async Task<string?> FindInLibraryAsync(TrackFile file, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (file.TargetPath != null && File.Exists(storage.LibraryPath(file.TargetPath)))
        {
            // Another song may have been filed at the path since this one moved away.
            var atTarget = await db.Library.AsNoTracking().FirstOrDefaultAsync(e => e.RelativePath == file.TargetPath, ct);
            if (atTarget == null || IsSameSong(atTarget, file.FinalTags)) return file.TargetPath;
        }

        if (file.FinalTags is not { MbRecordingId: { } recording, MbReleaseId: { } release }) return null;
        var paths = await db.Library.AsNoTracking().Where(e => e.MbRecordingId == recording && e.MbReleaseId == release)
            .Select(e => e.RelativePath).ToListAsync(ct);
        return paths.Count == 1 && File.Exists(storage.LibraryPath(paths[0])) ? paths[0] : null;
    }

    /// <summary>"A/B/X (2).m4a" is a numbered copy of "A/B/X.m4a" (<see cref="Storage.UniquePath"/>).</summary>
    internal static bool IsNumberedCopyOf(string path, string plain) =>
        Path.GetDirectoryName(path) == Path.GetDirectoryName(plain)
        && Path.GetExtension(path).Equals(Path.GetExtension(plain), StringComparison.OrdinalIgnoreCase)
        && Regex.IsMatch(Path.GetFileNameWithoutExtension(path), $@"^{Regex.Escape(Path.GetFileNameWithoutExtension(plain))} \(\d+\)$");

    /// <summary>The index entry holds the song with these tags: same MusicBrainz recording, else same title and album.</summary>
    private static bool IsSameSong(LibraryEntry entry, TagSet? tags) =>
        tags?.MbRecordingId != null
            ? string.Equals(entry.MbRecordingId, tags.MbRecordingId, StringComparison.OrdinalIgnoreCase)
            : string.Equals(entry.Title, tags?.Title, StringComparison.OrdinalIgnoreCase)
              && string.Equals(entry.Album, tags?.Album, StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// Rewrites a file that is in the library already (at <paramref name="fromRelativePath"/>) with its new
    /// <see cref="TrackFile.FinalTags"/> – another candidate was chosen for it – and moves it to its new
    /// <see cref="TrackFile.TargetPath"/>. Only tags and cover change, the audio stays; song ID, added date, rating,
    /// favorite and loudness stay with the file, so plays, favorites and playlists stay with the song.
    /// </summary>
    public async Task RefileAsync(TrackFile file, string fromRelativePath, CancellationToken ct)
    {
        if (file.FinalTags == null || file.TargetPath == null) throw new InvalidOperationException("Keine Tags zum Schreiben vorhanden");
        var settings = await settingsService.GetAsync(ct);
        var path = storage.LibraryPath(fromRelativePath);
        if (!Path.GetExtension(path).Equals(".m4a", StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("Nur M4A-Dateien können neu getaggt werden");

        var to = file.TargetPath;
        // A copy filed with "keep both" ("… (2).m4a") keeps its numbered name while the other copy is at the plain path, and
        // gets a numbered name of its own where the other copy is already (as when it was filed).
        if (file.DuplicateDecision == DuplicateDecision.KeepBoth && to != fromRelativePath && File.Exists(storage.LibraryPath(to)))
        {
            file.TargetPath = to = IsNumberedCopyOf(fromRelativePath, to)
                ? fromRelativePath
                : Path.GetRelativePath(storage.LibraryRoot, Storage.UniquePath(storage.LibraryPath(to)));
        }
        var moves = to != fromRelativePath;
        if (moves && File.Exists(storage.LibraryPath(to)))
            throw new InvalidOperationException($"Zieldatei existiert bereits: {to}");

        var cover = await GetRefileCoverAsync(file, path, settings, ct);
        // The audio stays the same: its fingerprint stays with the index entry.
        string? fingerprint;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            fingerprint = await db.Library.AsNoTracking().Where(e => e.RelativePath == fromRelativePath)
                .Select(e => e.Fingerprint).FirstOrDefaultAsync(ct);
        }

        TagIo.WriteM4a(path, file.FinalTags, cover.Embedded, SourceFor(file), await settingsService.GetRulesVersionAsync(ct));
        if (moves)
        {
            try
            {
                Storage.MovePreservingTime(path, storage.LibraryPath(to));
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                // The tags are written already: the file stays where it is, and that is saved, so it can be found again.
                logger.LogWarning(ex, "Moving rebooked {From} to {To} failed", fromRelativePath, to);
                AddEvent(file, $"Tags geschrieben, aber nicht verschoben ({to}): {ex.Message}", EventLevel.Warning);
                file.TargetPath = to = fromRelativePath;
                moves = false;
            }
        }

        AddEvent(file, moves ? $"Umgebucht: {fromRelativePath} → {to}" : $"Umgebucht, Tags neu geschrieben: {to}");

        // The file has been changed already: clean-up and index must not fail the rebook (the caller has to save the new
        // state of the file), a later library scan catches up with the index.
        try
        {
            if (moves)
            {
                // The song now belongs to another album: the old folder's cover does not go along.
                albumCovers.TrashLeftovers(Path.GetDirectoryName(fromRelativePath) ?? "");
                Storage.DeleteEmptyDirectories(Path.GetDirectoryName(path)!, storage.LibraryRoot);
            }

            await libraryIndexer.UpsertAsync(to, fingerprint != null ? FingerprintMatcher.Decode(fingerprint) : null, CancellationToken.None,
                replaces: moves ? fromRelativePath : null);
        }
        catch (Exception ex)
        {
            logger.LogWarning(ex, "Clean-up after rebooking {Path} failed", to);
            AddEvent(file, $"Aufräumen nach dem Umbuchen fehlgeschlagen: {ex.Message}", EventLevel.Warning);
        }

        var releaseId = cover.FromArchive ? file.FinalTags.MbReleaseId : null;
        // The song stays in its folder but belongs to another release now: when it is alone there, the folder cover is the
        // old release's and is replaced with the new one.
        if (!moves && (cover.Original != null || releaseId != null))
            await albumCovers.ReplaceForOnlySongAsync(to, cover.Original, releaseId, file.FinalTags.MbReleaseGroupId, CancellationToken.None);
        else
            await albumCovers.EnsureForSongAsync(to, cover.Original, releaseId, file.FinalTags.MbReleaseGroupId, CancellationToken.None);
    }

    /// <summary>
    /// Cover for <see cref="RefileAsync"/>: the downloaded/uploaded one of manually or externally tagged files, else the
    /// one of the MusicBrainz release; without either the cover in the library file stays.
    /// </summary>
    private async Task<FileCover> GetRefileCoverAsync(TrackFile file, string libraryFile, AppSettings settings, CancellationToken ct)
    {
        if (file.ManuallyTagged && file.ManualCoverFile != null && File.Exists(file.ManualCoverFile))
        {
            var upload = await File.ReadAllBytesAsync(file.ManualCoverFile, ct);
            // An image that cannot be read (an error page instead of a picture) must not remove the cover the file has.
            if (await audio.ResizeImageAsync(upload, settings.CoverSize, ct) is { } resized)
            {
                file.CoverSource = "Upload";
                return new FileCover(resized, upload);
            }
        }

        if (!file.ManuallyTagged && file.FinalTags?.MbReleaseId != null)
        {
            var caa = await coverArt.GetFrontAsync(file.FinalTags.MbReleaseId, file.FinalTags.MbReleaseGroupId, settings.CoverSize, ct);
            if (caa != null)
            {
                file.CoverSource = caa.Source;
                return new FileCover(await audio.SquareImageAsync(caa.Data, settings.CoverSize, ct) ?? caa.Data, FromArchive: true);
            }
        }

        AddEvent(file, "Kein Cover für den neuen Kandidaten geladen – das bisherige Cover der Datei bleibt", EventLevel.Warning);
        file.CoverSource = "Bisheriges Cover";
        return new FileCover(TagIo.ReadEmbeddedCover(libraryFile));
    }

    private async Task<FileCover> GetCoverAsync(TrackFile file, string source, AppSettings settings, CancellationToken ct)
    {
        if (file.ManualCoverFile != null && File.Exists(file.ManualCoverFile))
        {
            file.CoverSource = "Upload";
            var upload = await File.ReadAllBytesAsync(file.ManualCoverFile, ct);
            return new FileCover(await audio.ResizeImageAsync(upload, settings.CoverSize, ct), upload);
        }

        if (!file.ManuallyTagged && file.FinalTags?.MbReleaseId != null)
        {
            var caa = await coverArt.GetFrontAsync(file.FinalTags.MbReleaseId, file.FinalTags.MbReleaseGroupId, settings.CoverSize, ct);
            if (caa != null)
            {
                file.CoverSource = caa.Source;
                // Some covers in the archive are not square; album images always are.
                return new FileCover(await audio.SquareImageAsync(caa.Data, settings.CoverSize, ct) ?? caa.Data, FromArchive: true);
            }
        }

        // Local cover file next to the audio file (Picard: cover|folder|albumart).
        var dir = Path.GetDirectoryName(source)!;
        var local = Directory.EnumerateFiles(dir).FirstOrDefault(f => LocalCoverPattern().IsMatch(Path.GetFileName(f)));
        if (local != null)
        {
            file.CoverSource = $"Lokale Datei {Path.GetFileName(local)}";
            var image = await File.ReadAllBytesAsync(local, ct);
            return new FileCover(await audio.ResizeImageAsync(image, settings.CoverSize, ct), image);
        }

        var embedded = TagIo.ReadEmbeddedCover(source);
        if (embedded != null)
        {
            file.CoverSource = "Aus Originaldatei";
            return new FileCover(await audio.ResizeImageAsync(embedded, settings.CoverSize, ct), embedded);
        }

        file.CoverSource = null;
        return new FileCover(null);
    }

    /// <summary>
    /// When all files of a group are finished: move additional files (images) to the album
    /// folder and remove empty folders from the inbox.
    /// </summary>
    private async Task FinalizeGroupAsync(AppDbContext db, int groupId, CancellationToken ct)
    {
        var group = await db.Groups.Include(g => g.Files).FirstAsync(g => g.Id == groupId, ct);
        if (group.Open || group.Files.Any(f => f.Status is not (FileStatus.Done or FileStatus.Discarded or FileStatus.DuplicateDiscarded)))
            return;
        if (group.RelativeFolder == "") return;

        var settings = await settingsService.GetAsync(ct);
        var folder = storage.InboxPath(group.RelativeFolder);
        if (!Directory.Exists(folder)) return;

        var targetDir = group.Files.Where(f => f is { Status: FileStatus.Done, TargetPath: not null })
            .GroupBy(f => Path.GetDirectoryName(f.TargetPath!)!)
            .OrderByDescending(g => g.Count()).Select(g => g.Key).FirstOrDefault();

        foreach (var pattern in settings.AdditionalFilePatterns)
        {
            foreach (var extra in Directory.EnumerateFiles(folder, pattern, SearchOption.AllDirectories))
            {
                try
                {
                    if (targetDir != null)
                    {
                        var dest = Storage.UniquePath(Path.Combine(storage.LibraryPath(targetDir), Path.GetFileName(extra)));
                        Storage.MovePreservingTime(extra, dest);
                        // An own cover image that came along becomes the folder cover: album images are square.
                        // The original goes to the trash, as with every library file that is replaced.
                        if (AlbumCoverService.IsCoverFile(Path.GetFileName(dest)))
                            await audio.SquareImageFileAsync(dest, p => storage.KeepOriginalInTrash(p, ImageSquareService.TrashFolder), ct);
                    }
                    else
                    {
                        storage.MoveToTrash(extra, storage.RelativeToInbox(extra));
                    }
                }
                catch (Exception ex)
                {
                    logger.LogWarning(ex, "Could not move {File}", extra);
                }
            }
        }

        var stopAt = group.SourceProfile != null
            ? storage.InboxPath(group.RelativeFolder.Split(Path.DirectorySeparatorChar)[0])
            : storage.InboxRoot;
        Storage.DeleteEmptyDirectories(folder, stopAt);
    }

    // =====================================================================================
    // Helpers
    // =====================================================================================

    /// <summary>Value of the MUSICMANAGER_SOURCE tag: where the tags came from.</summary>
    public static string SourceFor(TrackFile file) =>
        file.ManuallyTagged ? file.ExternalSource ?? "manual" : file.Decision == DecisionSource.Ai ? "musicbrainz-ai" : "musicbrainz";

    /// <summary>
    /// A new file that is 100 % the same audio as a library file (<see cref="SameAudioChecker.IdenticalMatch"/>) goes to the
    /// trash with the status <see cref="FileStatus.DuplicateDiscarded"/>; the library file stays. True if it was discarded.
    /// <paramref name="filed"/>: the new file converted to the library format, whose quality is compared.
    /// </summary>
    public bool DiscardIfIdentical(TrackFile file, string source, AudioInfo filed)
    {
        if (SameAudioChecker.IdenticalMatch(file, filed) is not { } identical) return false;
        if (File.Exists(source))
            file.TrashPath = storage.MoveToTrash(source, file.RelativePath);
        file.DuplicateDecision = DuplicateDecision.KeepExisting;
        SetStatus(file, FileStatus.DuplicateDiscarded, $"Duplikat – 100 % gleich wie {identical.RelativePath}");
        AddEvent(file, $"Automatisch verworfen: 100 % gleiche Aufnahme wie {identical.RelativePath}, " +
                       "vorhandene Version behalten, neue Datei in den Papierkorb");
        return true;
    }

    public static void SetStatus(TrackFile file, FileStatus status, string? reason)
    {
        file.Status = status;
        file.StatusReason = reason;
        file.UpdatedAt = DateTimeOffset.UtcNow;
        if (status != FileStatus.Error) file.Error = null;
    }

    /// <summary>
    /// What is being done with the file right now, shown as its status text (and in the app bar). Written at
    /// once, separately from the pipeline's own context, so open pages see the step while it runs.
    /// </summary>
    private async Task StepAsync(TrackFile file, string step, CancellationToken ct)
    {
        file.StatusReason = step;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            await db.Files.Where(f => f.Id == file.Id).ExecuteUpdateAsync(s => s.SetProperty(f => f.StatusReason, step), ct);
        notifier.SetActivity($"{step}: {file.FileName}");
    }

    public static void AddEvent(TrackFile file, string message, EventLevel level = EventLevel.Info) =>
        file.Events.Add(new FileEvent { Message = message, Level = level });

    private void Fail(TrackFile file, Exception ex)
    {
        // MusicBrainz busy / network hiccup: queue the file again instead of failing it.
        if (MusicBrainzService.IsTransient(ex) && _transientRetries.AddOrUpdate(file.Id, 1, (_, n) => n + 1) <= MaxTransientRetries)
        {
            logger.LogWarning("Transient error for {File}, retrying later: {Message}", file.RelativePath, ex.Message);
            SetStatus(file, FileStatus.Queued, $"Vorübergehender Fehler, neuer Versuch in {TransientRetryDelay.TotalMinutes:0} Minute(n)");
            AddEvent(file, $"Vorübergehender Fehler ({ex.Message}) – wird später erneut verarbeitet", EventLevel.Warning);
            var groupId = file.GroupId;
            _ = Task.Run(async () =>
            {
                await Task.Delay(TransientRetryDelay);
                queue.Enqueue(new WorkItem(WorkKind.ProcessGroup, groupId));
            });
            return;
        }

        logger.LogError(ex, "Processing {File} failed", file.RelativePath);
        SetStatus(file, FileStatus.Error, ex.Message);
        file.Error = ex.ToString();
        AddEvent(file, $"Fehler: {ex.Message}", EventLevel.Error);
    }

    [GeneratedRegex(@"^(?:cover|folder|albumart)(.*)\.(?:jpe?g|png|gif|tiff?|webp)$", RegexOptions.IgnoreCase)]
    private static partial Regex LocalCoverPattern();
}
