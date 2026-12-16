using System.Globalization;
using System.Text.RegularExpressions;
using MusicManager.Core.Configuration;

namespace MusicManager.Core.Rules;

/// <summary>
/// Choosing and spelling genres. Votes from a source are weighted, filtered (blacklist, minimum share of
/// the strongest genre, maximum count) and written in title case like the existing library
/// ("Drum And Bass", "Hip Hop"), with abbreviations in capitals ("UK Garage", "EDM") and the user's
/// spelling map applied last.
/// </summary>
public static partial class GenreRules
{
    /// <summary>Folksonomy spellings (Last.fm, Deezer) → MusicBrainz genre names (lower case).</summary>
    private static readonly Dictionary<string, string> Variants = new(StringComparer.OrdinalIgnoreCase)
    {
        ["hip-hop"] = "hip hop",
        ["hiphop"] = "hip hop",
        ["rap/hip hop"] = "hip hop",
        ["drum & bass"] = "drum and bass",
        ["drum n bass"] = "drum and bass",
        ["drum'n'bass"] = "drum and bass",
        ["drum 'n' bass"] = "drum and bass",
        ["drumnbass"] = "drum and bass",
        ["dnb"] = "drum and bass",
        ["d&b"] = "drum and bass",
        ["rnb"] = "r&b",
        ["r'n'b"] = "r&b",
        ["rhythm and blues"] = "rhythm & blues",
        ["electronica/dance"] = "electronic",
        ["dance/electronic"] = "electronic",
        ["electro house"] = "electro house",
        ["synthpop"] = "synth-pop",
        ["synth pop"] = "synth-pop",
        ["lofi"] = "lo-fi",
        ["lo fi"] = "lo-fi",
        ["uk garage"] = "uk garage",
        ["ukg"] = "uk garage",
        ["2step"] = "2-step",
        ["2 step"] = "2-step",
    };

    /// <summary>Words written in capitals after title-casing.</summary>
    private static readonly Dictionary<string, string> Abbreviations = new(StringComparer.OrdinalIgnoreCase)
    {
        ["uk"] = "UK", ["us"] = "US", ["usa"] = "USA", ["nyc"] = "NYC", ["la"] = "LA", ["dj"] = "DJ",
        ["edm"] = "EDM", ["idm"] = "IDM", ["ebm"] = "EBM", ["mpb"] = "MPB", ["aor"] = "AOR", ["ccm"] = "CCM",
        ["r&b"] = "R&B", ["j-pop"] = "J-Pop", ["k-pop"] = "K-Pop", ["j-rock"] = "J-Rock", ["c-pop"] = "C-Pop",
    };

    /// <summary>Lower-case key used to compare genres from different sources.</summary>
    public static string Key(string genre)
    {
        var s = Spaces().Replace(genre.Trim().ToLowerInvariant(), " ");
        return Variants.TryGetValue(s, out var v) ? v : s;
    }

    /// <summary>Title case like the library ("drum and bass" → "Drum And Bass"), abbreviations in capitals.</summary>
    public static string Display(string key)
    {
        var titled = CultureInfo.InvariantCulture.TextInfo.ToTitleCase(key);
        return Word().Replace(titled, m => Abbreviations.TryGetValue(m.Value, out var a) ? a : m.Value);
    }

    /// <summary>
    /// Picks genres from votes: drops filtered names, keeps those with at least <see cref="AppSettings.MinGenreUsagePercent"/>
    /// of the strongest genre's votes, at most <see cref="AppSettings.MaxGenres"/>. Keys must already be normalized.
    /// </summary>
    public static List<string> Select(IReadOnlyDictionary<string, double> votes, AppSettings settings)
    {
        var filter = settings.GenreFilter.Select(Key).ToHashSet();
        var candidates = votes.Where(v => v.Value > 0 && !filter.Contains(v.Key)).ToList();
        if (candidates.Count == 0) return [];

        var max = candidates.Max(v => v.Value);
        return candidates
            .Where(v => v.Value * 100 >= max * settings.MinGenreUsagePercent)
            .OrderByDescending(v => v.Value).ThenBy(v => v.Key, StringComparer.Ordinal)
            .Take(settings.MaxGenres)
            .Select(v => v.Key)
            .ToList();
    }

    /// <summary>
    /// Votes from the genres the audio analysis recognized (Discogs "Genre---Style" with a score 0..1): each style with
    /// its score, each genre ("Funk / Soul" counts as Funk and Soul) with the score of its best style, so the genre comes
    /// along with its styles. Only names MusicBrainz knows as genres (<paramref name="known"/>, lower case) and styles
    /// from <paramref name="minScore"/> on count.
    /// <para>
    /// Fallback for the genre the model hears most (its styles added up) when none of its styles is that sure (the model
    /// spreads over many similar styles): the genre itself, without its styles, if they add up to at least
    /// <paramref name="minGenreScore"/> (e.g. "Hip Hop" from Conscious 10 %, Jazzy Hip-Hop 10 %, Boom Bap 7 %, …). Next to
    /// sure styles of other genres it is at most as strong as the strongest of them. None if MusicBrainz does not know it.
    /// The analyzer returns only the ten best styles, so the sums are over those; the 30 % were checked on such lists of
    /// the library (every song without genres reached 39 % or more).
    /// </para>
    /// </summary>
    public static Dictionary<string, double> AudioVotes(IEnumerable<Model.AudioGenre> genres, IReadOnlySet<string> known, double minScore = 0.1,
        double minGenreScore = 0.3)
    {
        var all = genres.ToList();
        var votes = new Dictionary<string, double>(StringComparer.Ordinal);
        foreach (var g in all.Where(g => g.Score >= minScore))
        {
            Vote(Key(g.Style), g.Score);
            foreach (var parent in Parents(g))
                Vote(Key(parent), g.Score);
        }

        // Fallback: the genre the model hears most, its styles taken together, when none of its styles is sure (a sure one
        // brought it along above). Added to the sure styles of other genres, so one of them just at the threshold does not
        // push it out; the selection then keeps the strong ones. If MusicBrainz does not know it, no genre from it, and
        // none from a weaker genre either.
        var best = all.GroupBy(g => g.Parent).Select(x => (Sample: x.First(), Score: x.Sum(g => g.Score), Sure: x.Any(g => g.Score >= minScore)))
            .OrderByDescending(x => x.Score).FirstOrDefault();
        // A small tolerance: styles adding up to exactly 30 % may sum to just under it in binary.
        if (best.Sample != null && !best.Sure && best.Score >= minGenreScore - 1e-9)
        {
            // Next to sure styles at most as strong as the strongest of them: a sum and single scores are different scales,
            // the genre joins them instead of pushing them out.
            var score = votes.Count > 0 ? Math.Min(best.Score, votes.Values.Max()) : best.Score;
            foreach (var parent in Parents(best.Sample))
                Vote(Key(parent), score);
        }

        return votes;

        static string[] Parents(Model.AudioGenre g) => g.Parent.Split(" / ", StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);

        void Vote(string key, double score)
        {
            if (known.Contains(key) && score > votes.GetValueOrDefault(key)) votes[key] = score;
        }
    }

    /// <summary>Adds votes under their normalized key.</summary>
    public static void Add(Dictionary<string, double> target, IEnumerable<KeyValuePair<string, int>> votes, double weight = 1)
    {
        foreach (var (name, count) in votes)
        {
            if (string.IsNullOrWhiteSpace(name)) continue;
            var key = Key(name);
            target[key] = target.GetValueOrDefault(key) + count * weight;
        }
    }

    /// <summary>
    /// Final spelling: title case, then the user's map ("Drum And Bass = Drum & Bass"; an empty right side drops
    /// the genre), duplicates removed, order kept.
    /// </summary>
    public static List<string> Finish(IEnumerable<string> genres, AppSettings settings)
    {
        var map = ParseMap(settings.GenreMap);
        var result = new List<string>();
        foreach (var g in genres)
        {
            if (string.IsNullOrWhiteSpace(g)) continue;
            var key = Key(g);
            var name = map.TryGetValue(key, out var mapped) ? mapped : Display(key);
            if (name.Length > 0 && !result.Contains(name, StringComparer.OrdinalIgnoreCase))
                result.Add(name);
        }

        return result;
    }

    /// <summary>"from = to" lines; keys are compared like <see cref="Key"/>.</summary>
    public static Dictionary<string, string> ParseMap(IEnumerable<string> lines)
    {
        var map = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var line in lines)
        {
            var i = line.IndexOf('=');
            if (i <= 0) continue;
            var from = Key(line[..i]);
            if (from.Length > 0) map[from] = line[(i + 1)..].Trim();
        }

        return map;
    }

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();

    [GeneratedRegex(@"[\p{L}\p{N}&-]+")]
    private static partial Regex Word();
}
