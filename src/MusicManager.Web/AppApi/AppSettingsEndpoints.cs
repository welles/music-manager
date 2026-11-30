using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using Microsoft.Extensions.Options;
using MusicManager.Core.Configuration;
using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>Which outside services have their keys: the web page greys out what needs a missing one.</summary>
public sealed record SettingsKeysDto(bool Anthropic, bool LastFm, bool Spotify, bool AcoustId);

/// <summary>
/// The settings ("Einstellungen") in the app: all of <see cref="AppSettings"/> as one JSON object (camelCase names,
/// enums as camelCase strings). The app sends back only what it changed; the server merges that into what it has, so
/// other fields (changed elsewhere meanwhile, or unknown to the app) stay as they are.
/// </summary>
public static class AppSettingsEndpoints
{
    private static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.Web)
    {
        Converters = { new JsonStringEnumConverter(JsonNamingPolicy.CamelCase, allowIntegerValues: false) },
    };

    public static void MapAppSettings(this RouteGroupBuilder api)
    {
        api.MapGet("/settings", async (SettingsService settings, CancellationToken ct) =>
            Results.Json(JsonSerializer.SerializeToNode(await settings.GetCopyAsync(ct), Options), Options));

        api.MapGet("/settings/keys", (IOptions<MusicManagerOptions> options) =>
        {
            var o = options.Value;
            return AppApiEndpoints.Json(new SettingsKeysDto(
                !string.IsNullOrWhiteSpace(o.AnthropicApiKey), !string.IsNullOrWhiteSpace(o.LastFmApiKey),
                !string.IsNullOrWhiteSpace(o.SpotifyClientId) && !string.IsNullOrWhiteSpace(o.SpotifyClientSecret),
                !string.IsNullOrWhiteSpace(o.AcoustIdApiKey)));
        });

        // Only the fields sent change: they are merged into the settings as stored now (objects field by field, lists
        // and values whole), so a page opened long ago does not undo what was changed elsewhere meanwhile.
        api.MapPut("/settings", async (JsonObject body, SettingsService settings, CancellationToken ct) =>
        {
            if (HasNull(body)) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Einstellungen dürfen nicht leer (null) sein.");
            var merged = (JsonObject)JsonSerializer.SerializeToNode(await settings.GetCopyAsync(ct), Options)!;
            Merge(merged, body);
            AppSettings? changed;
            try
            {
                changed = merged.Deserialize<AppSettings>(Options);
            }
            catch (JsonException e)
            {
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Ungültige Einstellungen: {e.Message}");
            }

            if (changed == null) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Keine Einstellungen");
            if (Problem(changed) is { } problem) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, problem);
            await settings.SaveAsync(changed, ct);
            return Results.Json(JsonSerializer.SerializeToNode(await settings.GetCopyAsync(ct), Options), Options);
        });
    }

    private static bool HasNull(JsonNode? node) => node switch
    {
        null => true,
        JsonObject o => o.Any(p => HasNull(p.Value)),
        JsonArray a => a.Any(HasNull),
        _ => false,
    };

    /// <summary>Puts [changes] into [target]: an object into the object of the same name, anything else in place.</summary>
    private static void Merge(JsonObject target, JsonObject changes)
    {
        foreach (var (key, value) in changes.ToList())
        {
            if (value is JsonObject inner && target[key] is JsonObject existing) Merge(existing, inner);
            else target[key] = value!.DeepClone();
        }
    }

    /// <summary>The limits of the web page's fields; the first one broken, in its words.</summary>
    private static string? Problem(AppSettings s)
    {
        static bool Unit(double v) => v is >= 0 and <= 1;
        if (s.InboxQuietSeconds < 0) return "Ruhezeit darf nicht negativ sein.";
        if (s.InboxScanIntervalSeconds < 2) return "Scan-Intervall: mindestens 2 s.";
        if (s.TrashRetentionDays < 0) return "Papierkorb aufbewahren: nicht negativ.";
        if (!Unit(s.AcoustIdMinScore)) return "AcoustID-Mindestscore: zwischen 0 und 1.";
        if (s.TextSearchMinScore is < 0 or > 100) return "Textsuche-Mindestscore: zwischen 0 und 100.";
        if (s.MaxRecordingsPerFile < 1) return "Max. Recordings je Datei: mindestens 1.";
        if (s.LengthToleranceSeconds < 0) return "Längentoleranz: nicht negativ.";
        if (s.ScoreMarginThreshold < 0) return "Mindestabstand zum Zweiten: nicht negativ.";
        if (!Unit(s.MinCandidateConfidence)) return "Mindest-Bewertung: zwischen 0 und 1.";
        if (s.ReportUnstarSeconds is < 0 or > 120) return "Melden per Favorit: zwischen 0 und 120 s.";
        if (s.CoverSize < 100) return "Cover-Größe: mindestens 100 px.";
        if (s.AacBitrateKbps is < 64 or > 512) return "AAC-Bitrate: zwischen 64 und 512 kbps.";
        if (s.MaxGenres < 0) return "Max. Genres: nicht negativ.";
        if (s.MinGenreUsagePercent is < 0 or > 100) return "Mindestanteil: zwischen 0 und 100 %.";
        if (!Unit(s.ExternalMinScore)) return "Mindest-Übereinstimmung: zwischen 0 und 1.";
        if (!Unit(s.AiMinConfidence)) return "Mindest-Sicherheit KI: zwischen 0 und 1.";
        if (s.AudioExtensions.Count == 0) return "Mindestens eine Audio-Dateiendung.";
        return null;
    }
}
