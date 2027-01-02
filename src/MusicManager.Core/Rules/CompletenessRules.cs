namespace MusicManager.Core.Rules;

public enum CompletenessVerdict
{
    /// <summary>Nothing suspicious.</summary>
    Complete,

    /// <summary>Shorter than the original and ends in the middle of the sound (or the end of the file is unreadable).</summary>
    Truncated,

    /// <summary>Much shorter than the original, but with a proper ending: probably another edit, or a wrong length in the source.</summary>
    TooShort,

    /// <summary>Ends in the middle of the sound and no source knows how long the original is.</summary>
    EndsAbruptly,
}

/// <summary>Length of the original according to a source ("MusicBrainz", "Spotify", "Deezer").</summary>
public sealed record ReferenceLength(double Seconds, string Source);

/// <summary>How a file ends, levels in dBFS (RMS).</summary>
/// <param name="LastLevel">Level of the last 100 ms.</param>
/// <param name="TailLevel">Level of the last 12 s.</param>
/// <param name="Damaged">The end of the file cannot be decoded: less audio than the file claims.</param>
public sealed record TrackEnd(double LastLevel, double TailLevel, bool Damaged);

/// <summary>
/// Is a song cut short (a broken download)? An abrupt end alone proves nothing: of 4831 library songs about 190 end at
/// full level (gapless albums, hard endings), nearly all of them with exactly the original's length. So the end
/// and the length of the original are judged together; the thresholds were set on those songs (one was really cut).
/// </summary>
public static class CompletenessRules
{
    /// <summary>With an abrupt end, this much missing is enough; sources differ by up to about 3 s for the same audio.</summary>
    public const double CutGapSeconds = 3;

    /// <summary>With a proper ending, only this much missing is worth a look.</summary>
    public const double ShortGapSeconds = 10;

    private const double LoudEnd = -30;
    private const double QuietEnd = -50;
    private const double QuietDrop = 10;

    /// <summary>The song stops while it sounds: loud, or (quiet music) still about as loud as the seconds before.</summary>
    public static bool EndsInSound(TrackEnd end) =>
        end.LastLevel > LoudEnd || (end.LastLevel > QuietEnd && end.LastLevel > end.TailLevel - QuietDrop);

    /// <summary>The source whose length is closest to the file: one source that agrees is enough, others may list another edit.</summary>
    public static ReferenceLength? Closest(double duration, IEnumerable<ReferenceLength> references) =>
        references.Where(r => r.Seconds > 0).OrderBy(r => Math.Abs(r.Seconds - duration)).FirstOrDefault();

    public static CompletenessVerdict Judge(double duration, TrackEnd end, IReadOnlyCollection<ReferenceLength> references)
    {
        if (end.Damaged) return CompletenessVerdict.Truncated;
        var abrupt = EndsInSound(end);
        if (Closest(duration, references) is not { } original)
            return abrupt ? CompletenessVerdict.EndsAbruptly : CompletenessVerdict.Complete;
        var missing = original.Seconds - duration;
        if (abrupt && missing > CutGapSeconds) return CompletenessVerdict.Truncated;
        return missing > ShortGapSeconds ? CompletenessVerdict.TooShort : CompletenessVerdict.Complete;
    }

    /// <summary>The verdict in words, for the review queue and the library.</summary>
    public static string? Describe(CompletenessVerdict verdict, double duration, double? original, string? source)
    {
        var length = original is { } o ? $"{Time(duration)} statt {Time(o)} ({source})" : Time(duration);
        return verdict switch
        {
            CompletenessVerdict.Truncated when original is { } r && r - duration > CutGapSeconds => $"Abgeschnitten: {length}, hört mitten im Ton auf",
            CompletenessVerdict.Truncated => $"Abgeschnitten: das Ende der Datei ist beschädigt ({Time(duration)})",
            CompletenessVerdict.TooShort => $"Kürzer als das Original: {length}, hat aber ein normales Ende – evtl. andere Version",
            CompletenessVerdict.EndsAbruptly => $"Hört mitten im Ton auf ({length}), die Länge des Originals ist unbekannt",
            _ => null,
        };
    }

    private static string Time(double seconds)
    {
        var s = (int)Math.Round(seconds);
        return $"{s / 60}:{s % 60:00}";
    }
}
