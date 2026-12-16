using System.Text.Json;
using MusicManager.Core.Configuration;
using MusicManager.Core.Rules;
using MusicManager.Core.Services;

namespace MusicManager.Tests;

public class GenreTests
{
    [Theory]
    [InlineData("drum and bass", "Drum And Bass")]
    [InlineData("Drum & Bass", "Drum And Bass")]
    [InlineData("dnb", "Drum And Bass")]
    [InlineData("hip-hop", "Hip Hop")]
    [InlineData("uk garage", "UK Garage")]
    [InlineData("mpb", "MPB")]
    [InlineData("edm", "EDM")]
    [InlineData("rnb", "R&B")]
    [InlineData("lo-fi", "Lo-Fi")]
    [InlineData("synthpop", "Synth-Pop")]
    [InlineData("k-pop", "K-Pop")]
    public void SpellingFollowsTheLibrary(string raw, string expected) =>
        Assert.Equal([expected], GenreRules.Finish([raw], new AppSettings()));

    [Fact]
    public void SelectionKeepsStrongGenresAndDropsTheFilter()
    {
        var votes = new Dictionary<string, double>();
        GenreRules.Add(votes, new Dictionary<string, int> { ["hip hop"] = 10, ["german hip hop"] = 6, ["seen live"] = 20, ["rap"] = 2 });
        Assert.Equal(["hip hop", "german hip hop"], GenreRules.Select(votes, new AppSettings()));
    }

    [Fact]
    public void WeightedRecordingGenresWinOverTheRelease()
    {
        var votes = new Dictionary<string, double>();
        GenreRules.Add(votes, new Dictionary<string, int> { ["uk garage"] = 3 }, weight: 2);
        GenreRules.Add(votes, new Dictionary<string, int> { ["drum and bass"] = 5 });
        Assert.Equal(["uk garage", "drum and bass"], GenreRules.Select(votes, new AppSettings()));
    }

    [Fact]
    public void OwnSpellingsAndRemovalsComeLast()
    {
        var settings = new AppSettings { GenreMap = ["Drum And Bass = Drum & Bass", "electronic ="] };
        Assert.Equal(["Drum & Bass", "Jungle"], GenreRules.Finish(["drum and bass", "Electronic", "jungle", "DnB"], settings));
    }

    [Fact]
    public void LastFmTopTagsAreParsed()
    {
        using var doc = JsonDocument.Parse("""
            {"toptags":{"tag":[{"name":"drum and bass","count":100},{"name":"seen live","count":"12"},{"name":"","count":5},{"name":"x","count":0}]}}
            """);
        Assert.Equal([new("drum and bass", 100), new KeyValuePair<string, int>("seen live", 12)], LastFmClient.Parse(doc.RootElement));

        using var error = JsonDocument.Parse("""{"error":6,"message":"Track not found"}""");
        Assert.Empty(LastFmClient.Parse(error.RootElement));
    }
}

public class GenreOriginTests
{
    [Theory]
    [InlineData("musicbrainz|high", "musicbrainz", MusicManager.Core.Model.GenreConfidence.High)]
    [InlineData("lastfm-artist|low", "lastfm-artist", MusicManager.Core.Model.GenreConfidence.Low)]
    [InlineData("ai|verylow", "ai", MusicManager.Core.Model.GenreConfidence.VeryLow)]
    [InlineData("existing", "existing", MusicManager.Core.Model.GenreConfidence.Medium)]
    public void OriginRoundTrips(string value, string source, MusicManager.Core.Model.GenreConfidence confidence)
    {
        var parsed = MusicManager.Core.Model.GenreOrigin.Parse(value);
        Assert.Equal((source, confidence), parsed);
    }

    [Fact]
    public void WeakGenresAreALibraryProblem()
    {
        var weak = new MusicManager.Core.Pipeline.LibraryTrack { RelativePath = "a.m4a", Genres = ["Hip Hop"], GenreOrigin = "lastfm-artist|low" };
        var good = new MusicManager.Core.Pipeline.LibraryTrack { RelativePath = "a.m4a", Genres = ["Hip Hop"], GenreOrigin = "musicbrainz|high" };
        Assert.Contains(MusicManager.Core.Pipeline.LibraryProblem.WeakGenre, weak.Problems("x"));
        Assert.DoesNotContain(MusicManager.Core.Pipeline.LibraryProblem.WeakGenre, good.Problems("x"));
    }

    [Fact]
    public void AudioGenresGiveStylesAndTheirGenreOnlyKnownOnes()
    {
        var known = new HashSet<string> { "electronic", "drum and bass", "funk", "soul", "neo soul", "house" };
        var recognized = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Electronic---Drum n Bass", 0.6), new("Funk / Soul---Neo Soul", 0.4), new("Electronic---Halftime", 0.3),
            new("Electronic---House", 0.05),
        };

        var votes = GenreRules.AudioVotes(recognized, known);

        // "Halftime" is no MusicBrainz genre, "House" too weak; "Funk / Soul" counts for both.
        Assert.Equal(0.6, votes["drum and bass"]);
        Assert.Equal(0.6, votes["electronic"]);
        Assert.Equal(0.4, votes["neo soul"]);
        Assert.Equal(0.4, votes["funk"]);
        Assert.Equal(0.4, votes["soul"]);
        Assert.False(votes.ContainsKey("house"));
        Assert.Equal(["Drum And Bass", "Electronic", "Funk", "Neo Soul", "Soul"],
            GenreRules.Finish(GenreRules.Select(votes, new AppSettings()), new AppSettings()));
    }

    private static readonly HashSet<string> Known = ["hip hop", "boom bap", "electronic", "rock", "funk", "soul", "pop"];

    [Fact]
    public void WithoutASureStyleTheGenreOfAllStylesTogetherIsTaken()
    {
        // Like Kai Straw – Slaughterhouse in the library: no style reaches 10 %, the Hip Hop styles here add up to 37.5 %.
        var recognized = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Hip Hop---Conscious", 0.098), new("Hip Hop---Jazzy Hip-Hop", 0.097), new("Electronic---Experimental", 0.08),
            new("Hip Hop---Boom Bap", 0.07), new("Electronic---Downtempo", 0.07), new("Hip Hop---Instrumental", 0.06),
            new("Hip Hop---Trip Hop", 0.05),
        };

        var votes = GenreRules.AudioVotes(recognized, Known);

        // Only the genre, not its unsure styles, and not the weaker Electronic.
        Assert.Equal(["hip hop"], votes.Keys);
        Assert.Equal(0.375, votes["hip hop"], 3);
        Assert.Equal(["Hip Hop"], GenreRules.Finish(GenreRules.Select(votes, new AppSettings()), new AppSettings()));
    }

    [Fact]
    public void TheFallbackTakesOnlyTheStrongestGenreAndNeedsEnoughTogether()
    {
        // "Folk, World, & Country" is strongest but no MusicBrainz genre: no genre, not the weaker "Funk / Soul".
        var folk = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Folk, World, & Country---Folk", 0.095), new("Folk, World, & Country---Flamenco", 0.095), new("Folk, World, & Country---Fado", 0.095),
            new("Folk, World, & Country---Raï", 0.095), new("Funk / Soul---Neo Soul", 0.095), new("Funk / Soul---Funk", 0.095),
            new("Funk / Soul---Gospel", 0.09), new("Funk / Soul---Disco", 0.05), new("Rock---Pop Rock", 0.08),
        };
        Assert.Empty(GenreRules.AudioVotes(folk, Known));

        // Spread over many genres, none reaches 30 % together: no genres.
        var spread = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Rock---Alternative Rock", 0.07), new("Hip Hop---Trap", 0.06), new("Electronic---House", 0.05), new("Pop---K-pop", 0.05),
        };
        Assert.Empty(GenreRules.AudioVotes(spread, Known));
        // Exactly 30 % together (0.29999999999999993 in binary) is enough.
        var exact = new List<MusicManager.Core.Model.AudioGenre> { new("Rock---Indie Rock", 0.09), new("Rock---Pop Rock", 0.09), new("Rock---Punk", 0.06), new("Rock---Grunge", 0.06) };
        Assert.Equal(["rock"], GenreRules.AudioVotes(exact, Known).Keys);

        // One style of another genre just at the threshold does not push out the genre heard most: both come.
        var mixed = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Hip Hop---Conscious", 0.098), new("Hip Hop---Jazzy Hip-Hop", 0.097), new("Electronic---Experimental", 0.10),
            new("Hip Hop---Boom Bap", 0.07), new("Hip Hop---Instrumental", 0.06), new("Hip Hop---Trip Hop", 0.05),
        };
        Assert.Equal(["Electronic", "Hip Hop"], GenreRules.Finish(GenreRules.Select(GenreRules.AudioVotes(mixed, Known), new AppSettings()), new AppSettings()));
        var mixedUnknown = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Non-Music---Field Recording", 0.10), new("Hip Hop---Conscious", 0.098), new("Hip Hop---Boom Bap", 0.09),
            new("Hip Hop---Trap", 0.09), new("Hip Hop---Pop Rap", 0.08), new("Hip Hop---Grime", 0.07),
        };
        Assert.Equal(["hip hop"], GenreRules.AudioVotes(mixedUnknown, Known).Keys);

        // A sure style MusicBrainz does not know (here "Non-Music"): no genres, not a weaker genre from the fallback.
        var unknownButSure = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Non-Music---Field Recording", 0.7), new("Electronic---Ambient", 0.08), new("Electronic---Drone", 0.08),
            new("Electronic---Experimental", 0.08), new("Electronic---Downtempo", 0.08),
        };
        Assert.Empty(GenreRules.AudioVotes(unknownButSure, Known));
    }
    [Fact]
    public void AFallbackGenreJoinsSureStylesOfAnotherGenreInsteadOfPushingThemOut()
    {
        // House is sure (14 %), the Hip Hop styles are not but add up to 31 %: the sum must not outweigh the sure style.
        var known = new HashSet<string> { "house", "electronic", "hip hop" };
        var recognized = new List<MusicManager.Core.Model.AudioGenre>
        {
            new("Electronic---House", 0.14), new("Electronic---Techno", 0.09), new("Electronic---Deep House", 0.07),
            new("Hip Hop---Trap", 0.08), new("Hip Hop---Cloud Rap", 0.07), new("Hip Hop---Grime", 0.06), new("Hip Hop---Conscious", 0.05),
            new("Hip Hop---Pop Rap", 0.05),
        };

        var genres = GenreRules.Finish(GenreRules.Select(GenreRules.AudioVotes(recognized, known), new AppSettings()), new AppSettings());

        Assert.Equal(["Electronic", "Hip Hop", "House"], genres);
    }
}
