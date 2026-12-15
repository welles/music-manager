namespace MusicManager.Core.Model;

/// <summary>A Discogs genre and style the audio analysis recognized ("Electronic---Drum n Bass"), with its score 0..1.</summary>
public sealed record AudioGenre(string Name, double Score)
{
    /// <summary>The Discogs genre ("Electronic").</summary>
    [System.Text.Json.Serialization.JsonIgnore]
    public string Parent => Name.Split("---", 2)[0];

    /// <summary>The Discogs style ("Drum n Bass"), or the genre when there is none.</summary>
    [System.Text.Json.Serialization.JsonIgnore]
    public string Style => Name.Split("---", 2) is [_, var style] ? style : Name;
}
