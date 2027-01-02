using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Tests.Subsonic;

/// <summary>Songs cut short by a broken download: held back before filing, found in the library. Real audio needs ffmpeg.</summary>
public sealed class CompletenessTests
{
    private static readonly TrackEnd Loud = new(-14, -10, false);
    private static readonly TrackEnd Silent = new(-90, -14, false);
    private const string Song = "A/A - Song.m4a";

    private static ReferenceLength[] Original(params double[] seconds) => seconds.Select(s => new ReferenceLength(s, "MusicBrainz")).ToArray();

    [Theory]
    // "Storm (Vivid Version)": 131 s of 279 s at full level.
    [InlineData(131, -14, -10, new[] { 279.0 }, CompletenessVerdict.Truncated)]
    // Gapless albums and hard endings have the original's length.
    [InlineData(234, -18, -11, new[] { 235.0 }, CompletenessVerdict.Complete)]
    // Another source confirms the length although MusicBrainz lists a longer one.
    [InlineData(201, -14, -10, new[] { 289.0, 201.0 }, CompletenessVerdict.Complete)]
    // Quiet music that stops without fading.
    [InlineData(100, -42, -40, new[] { 200.0 }, CompletenessVerdict.Truncated)]
    [InlineData(173.5, -39, -8, new[] { 180.0 }, CompletenessVerdict.Complete)]
    [InlineData(228, -120, -32, new[] { 341.0 }, CompletenessVerdict.TooShort)]
    [InlineData(235, -22, -23, new[] { 203.0 }, CompletenessVerdict.Complete)]
    [InlineData(212, -23, -11, new double[0], CompletenessVerdict.EndsAbruptly)]
    [InlineData(212, -90, -11, new double[0], CompletenessVerdict.Complete)]
    public void LengthAndEndAreJudgedTogether(double duration, double last, double tail, double[] originals, CompletenessVerdict expected) =>
        Assert.Equal(expected, CompletenessRules.Judge(duration, new TrackEnd(last, tail, false), Original(originals)));

    [Fact]
    public void ADamagedEndIsAlwaysCut() =>
        Assert.Equal(CompletenessVerdict.Truncated, CompletenessRules.Judge(200, Silent with { Damaged = true }, Original(200)));

    [Fact]
    public void TheFindingNamesBothLengths() =>
        Assert.Equal("Abgeschnitten: 2:11 statt 4:39 (MusicBrainz), hört mitten im Ton auf",
            CompletenessRules.Describe(CompletenessRules.Judge(131.2, Loud, Original(278.9)), 131.2, 278.9, "MusicBrainz"));

    [Fact]
    public void ACutFileStillKnowsItsTrackByIsrc()
    {
        // The score counts the length, so the right track rates low; YouTube lengths and other tracks do not count.
        var file = new TrackFile
        {
            RelativePath = "x.mp3",
            ExternalMatches =
            [
                new ExternalMatch { Source = "deezer", Id = "1", Title = "S", DurationSeconds = 200, Isrc = "DE1", Score = 0.7 },
                new ExternalMatch { Source = "spotify", Id = "2", Title = "S", DurationSeconds = 90, Isrc = "DE2", Score = 0.7 },
                new ExternalMatch { Source = "youtube", Id = "3", Title = "S", DurationSeconds = 100, FromTagLink = true },
            ],
        };
        Assert.Equal([new ReferenceLength(200, "Deezer")], CompletenessService.KnownLengths(file, null, "de1"));
    }

    private static async Task NoiseAsync(string path, double seconds, string filter = "anull")
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var r = await ProcessRunner.RunAsync("ffmpeg",
            ["-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", $"anoisesrc=d={seconds}:c=pink:r=44100:seed=7", "-af", filter, path],
            CancellationToken.None);
        Assert.Equal(0, r.ExitCode);
    }

    private static TagSet Tags => new() { Title = "Song", Artist = "A", AlbumArtist = "A", Album = "Al", Genres = ["Rock"] };

    private static TrackFile Import(FileStatus status, double duration, double original) => new()
    {
        RelativePath = "dl/song.flac", Status = status, Codec = "flac", DurationSeconds = duration, FinalTags = Tags, TargetPath = Song,
        ExternalMatches = [new ExternalMatch { Source = "deezer", Id = "1", Title = "Song", DurationSeconds = original, Score = 1 }],
        Group = new InboxGroup { RelativeFolder = "dl", Open = false }, CompletedAt = DateTimeOffset.UtcNow,
    };

    private static async Task<int> AddAsync(SubsonicTestHost app, TrackFile file)
    {
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        db.Files.Add(file);
        await db.SaveChangesAsync();
        return file.Id;
    }

    private static async Task<TrackFile> FileAsync(SubsonicTestHost app, int id)
    {
        await using var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        return await db.Files.AsNoTracking().FirstAsync(f => f.Id == id);
    }

    private static async Task<LibraryTrack> TrackAsync(SubsonicTestHost app) => Assert.Single(await app.Get<LibraryCatalog>().GetTracksAsync());

    [Fact]
    public async Task ACutFileWaitsForTheUserAndIsFiledOnlyWhenConfirmed()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        var inbox = Path.Combine(app.Root, "inbox", "dl", "song.flac");
        await NoiseAsync(inbox, 20);
        var id = await AddAsync(app, Import(FileStatus.Approved, 20, 60));

        await app.Get<MatchingPipeline>().WriteFileAsync(id, CancellationToken.None);

        var held = await FileAsync(app, id);
        Assert.Equal(FileStatus.NeedsReview, held.Status);
        Assert.Equal("Abgeschnitten: 0:20 statt 1:00 (Deezer), hört mitten im Ton auf", held.StatusReason);
        Assert.True(ReviewService.CanApprove(held));
        Assert.True(File.Exists(inbox));
        Assert.False(File.Exists(Path.Combine(app.LibraryRoot, Song)));

        // The bulk takeover of MusicBrainz candidates must not replace the tags of a held file.
        held.Candidates = [new ReleaseCandidate { RecordingId = "r", RecordingTitle = "Song", RecordingArtist = "A", MatchSource = "search", Release = new ReleaseAppearance { ReleaseId = "x", Title = "Al" } }];
        held.AiCandidateCheck = new AiDecisionRecord { Decision = "confirm", ReleaseId = "x", RecordingId = "r", Accepted = true };
        Assert.Null(ReviewService.ScoredCandidate(held));
        held.CompletenessWarning = null;
        Assert.NotNull(ReviewService.ScoredCandidate(held));

        await app.Get<ReviewService>().ApproveAsync(id);
        Assert.Null((await FileAsync(app, id)).CompletenessWarning);
        await app.Get<MatchingPipeline>().WriteFileAsync(id, CancellationToken.None);

        Assert.Equal(FileStatus.Done, (await FileAsync(app, id)).Status);
        // Confirmed once: the library check does not report it again.
        Assert.True(await app.Get<CompletenessService>().PassAsync(CancellationToken.None));
        Assert.Null((await TrackAsync(app)).Incomplete);
    }

    [Fact]
    public async Task ACompleteFileIsFiled()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        await NoiseAsync(Path.Combine(app.Root, "inbox", "dl", "song.flac"), 20);
        var id = await AddAsync(app, Import(FileStatus.Approved, 20, 21));

        await app.Get<MatchingPipeline>().WriteFileAsync(id, CancellationToken.None);

        Assert.Equal(FileStatus.Done, (await FileAsync(app, id)).Status);
    }

    [Fact]
    public async Task ACutSongInTheLibraryIsFoundUntilItIsReplaced()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        var path = Path.Combine(app.LibraryRoot, Song);
        await NoiseAsync(path, 20);
        TagIo.WriteM4a(path, Tags, null, "deezer");
        await AddAsync(app, Import(FileStatus.Done, 60, 60));
        await app.ScanAsync();
        var check = app.Get<CompletenessService>();

        Assert.True(await check.PassAsync(CancellationToken.None));

        var cut = await TrackAsync(app);
        Assert.Contains(LibraryProblem.Truncated, cut.Problems(""));
        Assert.Equal("Abgeschnitten: 0:20 statt 1:00 (Deezer), hört mitten im Ton auf", cut.IncompleteText);
        Assert.Equal(1, (await check.GetStateAsync()).Truncated);

        // The complete song, which begins like the cut one.
        await NoiseAsync(path, 60);
        TagIo.WriteM4a(path, Tags, null, "deezer");
        await app.ScanAsync();
        Assert.Null((await TrackAsync(app)).Incomplete);
        Assert.True(await check.PassAsync(CancellationToken.None));
        Assert.Null((await TrackAsync(app)).Incomplete);
        Assert.Equal(1, (await check.GetStateAsync()).Checked);
    }

    [Fact]
    public async Task UnreadableSongsDoNotHoldUpTheOthers()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        var path = Path.Combine(app.LibraryRoot, Song);
        await NoiseAsync(path, 20);
        TagIo.WriteM4a(path, Tags, null, "deezer");
        await app.ScanAsync();
        // Newer than the real song, so they come first: six files that are gone and one that is no audio at all.
        await File.WriteAllTextAsync(Path.Combine(app.LibraryRoot, "broken.m4a"), "no audio");
        var names = Enumerable.Range(0, 6).Select(i => $"gone{i}.m4a").Append("broken.m4a");
        await app.SeedAsync(names.Select(n => new LibraryEntry
        {
            RelativePath = n, SongId = $"tr-{n}", DurationSeconds = 100, AddedAt = DateTimeOffset.UtcNow.AddDays(1),
        }));
        var check = app.Get<CompletenessService>();

        Assert.False(await check.PassAsync(CancellationToken.None));

        var tracks = await app.Get<LibraryCatalog>().GetTracksAsync();
        Assert.Equal(CompletenessVerdict.EndsAbruptly, tracks.Single(t => t.Title == "Song").Incomplete);
        Assert.Equal(CompletenessVerdict.Truncated, tracks.Single(t => t.RelativePath == "broken.m4a").Incomplete);
        Assert.Equal(2, (await check.GetStateAsync()).Checked);
    }

    [Fact]
    public async Task AnAcceptedSongIsNoLongerListed()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        var path = Path.Combine(app.LibraryRoot, Song);
        await NoiseAsync(path, 20);
        TagIo.WriteM4a(path, Tags, null, "deezer");
        await app.ScanAsync();
        var check = app.Get<CompletenessService>();
        Assert.True(await check.PassAsync(CancellationToken.None));
        var song = await TrackAsync(app);
        Assert.Contains(LibraryProblem.MaybeTruncated, song.Problems(""));

        Assert.Equal(1, await check.AcceptAsync([song.SongId!]));

        Assert.Null((await TrackAsync(app)).Incomplete);
        Assert.Equal(0, (await check.GetStateAsync()).Suspicious);
    }

    [Fact]
    public async Task TheEndIsMeasured()
    {
        if (!await FfmpegTestTools.AvailableAsync()) return;
        using var app = new SubsonicTestHost();
        var audio = app.Get<AudioTools>();
        var path = Path.Combine(app.Root, "x.m4a");

        await NoiseAsync(path, 20);
        Assert.True(CompletenessRules.EndsInSound(await audio.MeasureEndAsync(path, 20, CancellationToken.None)));
        // Shorter than the measured part.
        await NoiseAsync(path, 5);
        Assert.Equal((true, false), await audio.MeasureEndAsync(path, 5, CancellationToken.None) is var s ? (CompletenessRules.EndsInSound(s), s.Damaged) : default);
        await NoiseAsync(path, 20, "afade=t=out:st=15:d=5");
        Assert.False(CompletenessRules.EndsInSound(await audio.MeasureEndAsync(path, 20, CancellationToken.None)));

        // The index at the front still promises 20 s, the audio stops half way.
        var whole = Path.Combine(app.Root, "whole.m4a");
        var r = await ProcessRunner.RunAsync("ffmpeg", ["-nostdin", "-v", "error", "-i", path, "-c", "copy", "-movflags", "+faststart", whole], CancellationToken.None);
        Assert.Equal(0, r.ExitCode);
        var bytes = await File.ReadAllBytesAsync(whole);
        await File.WriteAllBytesAsync(path, bytes[..(bytes.Length * 6 / 10)]);
        Assert.True((await audio.MeasureEndAsync(path, 20, CancellationToken.None)).Damaged);
    }

    [Theory]
    [InlineData("x.flac", false, true)]
    [InlineData("x.m4a", false, true)]
    [InlineData("x.mp4", true, false)]
    [InlineData("x.mp3", false, false)]
    public void OnlySomeFormatsStateTheirExactLength(string path, bool video, bool exact)
    {
        Assert.Equal(exact, AudioTools.HasExactLength(path, new AudioInfo("x", 279, 256, video)));
        // Broken off between two frames: no decoding error, only the length tells.
        Assert.Equal(exact, AudioTools.IsTruncated(279, 131, "", AudioTools.HasExactLength(path, new AudioInfo("x", 279, 256, video))));
    }
}
