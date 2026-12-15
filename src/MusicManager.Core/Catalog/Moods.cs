using MusicManager.Core.Data;

namespace MusicManager.Core.Catalog;

/// <summary>A mood: which analyzed songs fit it (see <see cref="Moods"/>).</summary>
/// <param name="Slug">Part of the playlist ID and the cover's file name.</param>
public sealed record Mood(string Slug, string Name, string Comment, Func<AudioAnalysis, bool> Fits);

/// <summary>
/// The moods of the mood playlists, worked out from the audio analysis (<see cref="AudioAnalysis"/>). The thresholds were
/// set on a random sample of 400 songs of the library: each mood should hold a few hundred songs of a library of some
/// thousands, and a song may fit several moods or none. The classifiers give probabilities (0..1): "happy ≥ 0.6" means the
/// model is fairly sure the song sounds happy.
/// </summary>
public static class Moods
{
    public static readonly Mood GoodMood = new("gute-laune", "Gute Laune",
        "Fröhliche Lieder ohne Schwermut und ohne Härte.",
        a => a.Happy >= 0.6 && a.Sad < 0.3 && a.Aggressive < 0.35);

    public static readonly Mood Summer = new("sommer", "Sommer",
        "Fröhlich, entspannt und tanzbar.",
        a => a.Happy >= 0.5 && a.Relaxed >= 0.5 && a.Danceable >= 0.8 && a.Aggressive < 0.2);

    public static readonly Mood Groove = new("groove", "Groove",
        "Sehr tanzbar und gut gelaunt, aber nicht hart.",
        a => a.Danceable >= 0.95 && a.Happy >= 0.4 && a.Aggressive < 0.3 && a.Relaxed >= 0.3);

    public static readonly Mood Party = new("party", "Party",
        "Partytauglich und tanzbar.",
        a => a.Party >= 0.85 && a.Danceable >= 0.9 && a.Sad < 0.3);

    public static readonly Mood SingAlong = new("mitsingen", "Zum Mitsingen",
        "Eingängige Lieder mit Gesang und guter Laune.",
        a => a.Voice >= 0.9 && a.Approachability >= 0.7 && a.Happy >= 0.4 && a.Aggressive < 0.5);

    public static readonly Mood Workout = new("workout", "Workout",
        "Schnell (ab 118 BPM), mitreißend, energisch oder partytauglich.",
        a => a.Bpm >= 118 && (a.Aggressive >= 0.4 || a.Party >= 0.85) && a.Engagement >= 0.75 && a.Relaxed < 0.4);

    public static readonly Mood FullForce = new("volle-wucht", "Volle Wucht",
        "Hart und aggressiv.",
        a => a.Aggressive >= 0.6);

    public static readonly Mood Dark = new("duester", "Düster",
        "Dunkel, ohne Fröhlichkeit, eher hart oder elektronisch.",
        a => a.Happy < 0.15 && a.Sad < 0.6 && a.Relaxed < 0.6 && (a.Aggressive >= 0.2 || a.Electronic >= 0.6));

    public static readonly Mood Chill = new("chill", "Chill",
        "Entspannt, ohne Härte und nicht traurig.",
        a => a.Relaxed >= 0.7 && a.Aggressive < 0.15 && a.Sad < 0.5 && a.Party < 0.7);

    public static readonly Mood Lounge = new("lounge", "Lounge",
        "Entspannte, tanzbare Elektronik.",
        a => a.Relaxed >= 0.6 && a.Danceable >= 0.7 && a.Electronic >= 0.5 && a.Aggressive < 0.1 && a.Sad < 0.6);

    public static readonly Mood Focus = new("fokus", "Fokus",
        "Instrumental und ruhig genug zum Arbeiten.",
        a => a.Voice < 0.4 && a.Aggressive < 0.3 && a.Party < 0.7);

    public static readonly Mood Calm = new("zur-ruhe-kommen", "Zur Ruhe kommen",
        "Sehr ruhig, nicht tanzbar, ohne jede Härte.",
        a => a.Relaxed >= 0.85 && a.Party < 0.3 && a.Aggressive < 0.05 && a.Danceable < 0.8);

    public static readonly Mood Acoustic = new("akustisch", "Akustisch",
        "Handgemacht, kaum Elektronik.",
        a => a.Acoustic >= 0.7 && a.Electronic < 0.3);

    public static readonly Mood Melancholic = new("melancholisch", "Melancholisch",
        "Traurige und nachdenkliche Lieder.",
        a => a.Sad >= 0.6 && a.Happy < 0.4);

    /// <summary>In the order the playlists are listed: from lively to calm.</summary>
    public static readonly IReadOnlyList<Mood> Every =
        [GoodMood, Summer, Groove, Party, SingAlong, Workout, FullForce, Dark, Chill, Lounge, Focus, Calm, Acoustic, Melancholic];
}
