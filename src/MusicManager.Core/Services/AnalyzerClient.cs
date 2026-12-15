using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.Extensions.Options;
using MusicManager.Core.Configuration;
using MusicManager.Core.Model;

namespace MusicManager.Core.Services;

/// <summary>What the analyzer service answers for a song (see <c>analyzer/analyzer.py</c>).</summary>
public sealed class AnalyzerResult
{
    public string Version { get; init; } = "";
    public double Duration { get; init; }
    public double? Bpm { get; init; }
    public double Happy { get; init; }
    public double Sad { get; init; }
    public double Relaxed { get; init; }
    public double Aggressive { get; init; }
    public double Party { get; init; }
    public double Danceable { get; init; }
    public double Voice { get; init; }
    public double Acoustic { get; init; }
    public double Electronic { get; init; }
    public double Approachability { get; init; }
    public double Engagement { get; init; }
    public List<AudioGenre> Genres { get; init; } = [];
}

/// <summary>The analyzer could not read the file (damaged, too short); the service itself works.</summary>
public sealed class AnalyzerFileException(string message) : Exception(message);

/// <summary>
/// Client of the audio analysis service (<see cref="MusicManagerOptions.AnalyzerUrl"/>): sends the audio file and gets
/// moods, tempo and genres back. The service needs no access to the library, the file goes in the request.
/// </summary>
public sealed class AnalyzerClient(HttpClient http, IOptions<MusicManagerOptions> options)
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        NumberHandling = JsonNumberHandling.AllowReadingFromString,
    };

    /// <summary>Largest file the service takes (<c>MAX_BODY</c> in <c>analyzer.py</c>).</summary>
    internal const long MaxUpload = 1024L * 1024 * 1024;

    public bool Enabled => BaseUrl != null;

    private Uri? BaseUrl => Uri.TryCreate(options.Value.AnalyzerUrl?.Trim().TrimEnd('/') + "/", UriKind.Absolute, out var u)
                            && u.Scheme is "http" or "https" ? u : null;

    /// <summary>Analysis version of the service; throws when it cannot be reached.</summary>
    public async Task<string> GetVersionAsync(CancellationToken ct)
    {
        var health = await http.GetFromJsonAsync<JsonElement>(new Uri(BaseUrl ?? throw NotConfigured(), "health"), Json, ct);
        return health.TryGetProperty("version", out var v) ? v.GetString() ?? "" : "";
    }

    /// <summary>
    /// Analyzes the audio file at <paramref name="path"/>. Throws <see cref="AnalyzerFileException"/> when the service
    /// cannot read the file (422: undecodable, too short, empty), any other exception when the service is unavailable.
    /// </summary>
    public async Task<AnalyzerResult> AnalyzeAsync(string path, CancellationToken ct)
    {
        await using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16, useAsync: true);
        // The service refuses these before reading the upload; it may only reset the connection then.
        if (file.Length == 0) throw new AnalyzerFileException("empty file");
        if (file.Length > MaxUpload) throw new AnalyzerFileException("file too large");
        using var content = new StreamContent(file);
        content.Headers.ContentType = new("application/octet-stream");
        content.Headers.ContentLength = file.Length;
        // The service recognizes the format by the extension (letters and digits only).
        var ext = new string(Path.GetExtension(path).TrimStart('.').ToLowerInvariant().Where(char.IsAsciiLetterOrDigit).ToArray());
        if (ext.Length is 0 or > 5) ext = "m4a";
        using var response = await http.PostAsync(new Uri(BaseUrl ?? throw NotConfigured(), $"analyze?ext={ext}"), content, ct);
        if (response.StatusCode == HttpStatusCode.UnprocessableEntity)
        {
            var error = await response.Content.ReadFromJsonAsync<JsonElement>(Json, ct);
            throw new AnalyzerFileException(error.TryGetProperty("error", out var e) ? e.GetString() ?? "unbekannter Fehler" : "unbekannter Fehler");
        }

        response.EnsureSuccessStatusCode();
        return await response.Content.ReadFromJsonAsync<AnalyzerResult>(Json, ct)
               ?? throw new InvalidOperationException("Leere Antwort der Audioanalyse");
    }

    private static InvalidOperationException NotConfigured() => new("Keine Audioanalyse konfiguriert (MusicManager__AnalyzerUrl)");
}
