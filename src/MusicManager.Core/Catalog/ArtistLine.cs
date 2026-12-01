namespace MusicManager.Core.Catalog;

/// <summary>
/// The artist line as shown in the web and the app: the artists are separated by " • " instead of "&amp;" and ","
/// ("A, B &amp; C feat. D" → "A • B • C feat. D"), so names that contain "&amp;" ("Simon &amp; Garfunkel") stay
/// readable. Only separators between the known artists are replaced; the rest ("feat.", "x", …) stays.
/// </summary>
public static class ArtistLine
{
    public const string Separator = " • ";

    public static string? Format(string? display, IReadOnlyList<string> names)
    {
        if (string.IsNullOrWhiteSpace(display)) return names.Count > 0 ? string.Join(Separator, names) : display;
        if (names.Count < 2) return display;

        var sb = new System.Text.StringBuilder();
        var pos = 0;
        var first = true;
        foreach (var name in names)
        {
            var at = display.IndexOf(name, pos, StringComparison.OrdinalIgnoreCase);
            if (at < 0) break;
            var between = display[pos..at];
            sb.Append(!first && between.Trim() is "&" or "," ? Separator : between);
            sb.Append(display, at, name.Length);
            pos = at + name.Length;
            first = false;
        }

        sb.Append(display, pos, display.Length - pos);
        return sb.ToString();
    }
}
