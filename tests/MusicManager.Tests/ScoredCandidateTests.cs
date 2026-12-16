using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;

namespace MusicManager.Tests;

/// <summary>Which files the button "MusicBrainz ab … Punkten" takes: enough points and the AI's yes to exactly that candidate.</summary>
public class ScoredCandidateTests
{
    private static ReleaseCandidate Candidate(string release, double score) => new()
    {
        RecordingId = "rec", RecordingTitle = "T", RecordingArtist = "A", Score = score, MaxScore = 164,
        Release = new ReleaseAppearance { ReleaseId = release, Title = "Album " + release },
    };

    private static AiDecisionRecord Check(bool fits, string release = "best") => new()
    {
        Decision = fits ? "confirm" : "reject", ReleaseId = release, RecordingId = "rec", Accepted = fits, Reasoning = "r",
    };

    private static TrackFile File(AiDecisionRecord? check, FileStatus status = FileStatus.NeedsReview, string? selected = null) => new()
    {
        RelativePath = "A/1.flac",
        Status = status,
        Candidates = [Candidate("best", 140), Candidate("other", 120)],
        SelectedCandidateKey = selected,
        AiCandidateCheck = check,
    };

    [Fact]
    public void TakesTheBestCandidateTheAiSaidYesTo()
    {
        var best = ReviewService.ScoredCandidate(File(Check(true)));
        Assert.Equal("rec/best", best?.Key);
        Assert.Equal(140, best!.Score);
    }

    [Fact]
    public void AnAiNoKeepsTheFileHoweverHighItsScore() => Assert.Null(ReviewService.ScoredCandidate(File(Check(false))));

    [Fact]
    public void WithoutAnAnswerYetNothingIsTaken() => Assert.Null(ReviewService.ScoredCandidate(File(null)));

    [Fact]
    public void AYesForAnotherCandidateDoesNotCount()
    {
        // The best candidate changed (e.g. after a retry) since the AI answered: its yes was for another release.
        var file = File(Check(true, "other"));
        Assert.Null(ReviewService.ScoredCandidate(file));
        Assert.Null(ReviewService.AiCheckOf(file));
    }

    [Theory]
    [InlineData(FileStatus.Error)]
    [InlineData(FileStatus.Duplicate)]
    [InlineData(FileStatus.Approved)]
    [InlineData(FileStatus.Done)]
    public void OnlyFilesWaitingForADecision(FileStatus status) => Assert.Null(ReviewService.ScoredCandidate(File(Check(true), status)));

    [Fact]
    public void AWeakCandidateOfAFileNotFoundCounts() =>
        Assert.NotNull(ReviewService.ScoredCandidate(File(Check(true), FileStatus.NotInMusicBrainz)));

    [Fact]
    public void AFileWithAChosenCandidateIsLeftToItsPreview() =>
        Assert.Null(ReviewService.ScoredCandidate(File(Check(true), selected: "rec/best")));
}
