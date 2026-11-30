using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Core.Rules;

namespace MusicManager.Web.AppApi;

/// <summary>An artist rule. Kind: forceSplit ("Aufteilen"), forceReplace ("Ersetzen"), noSplit ("Nie aufteilen").</summary>
public sealed record ArtistRuleDto(int Id, string Kind, string Pattern, string? Replacement, string? Comment);

/// <summary>Pre-cleaning for the files of one inbox subfolder.</summary>
public sealed record SourceProfileDto(
    int Id, string Name, string FolderName, bool Enabled, bool SplitCommaWithoutSpace, bool TrimTrackTotal, bool DropPlaylistAlbum,
    IReadOnlyList<string> DeleteTags);

public sealed record RulesDto(IReadOnlyList<ArtistRuleDto> ArtistRules, IReadOnlyList<string> Splitters, IReadOnlyList<SourceProfileDto> Sources);

/// <summary>A new rule without an ID, a changed one with it.</summary>
public sealed record ArtistRuleRequest(int? Id, string? Kind, string? Pattern, string? Replacement, string? Comment);

public sealed record SourceProfileRequest(
    int? Id, string? Name, string? FolderName, bool Enabled, bool SplitCommaWithoutSpace, bool TrimTrackTotal, bool DropPlaylistAlbum,
    List<string>? DeleteTags);

public sealed record SplittersRequest(List<string>? Splitters);

public sealed record RuleTestRequest(string? Artist, string? Title);

public sealed record RuleTestDto(string? Artist, IReadOnlyList<string> Artists, string? Title, string? Remixer, string Path);

/// <summary>
/// The rules ("Regeln") in the app, as on the web page: artist rules, artist separators, source profiles, and a test of
/// what the rules make of an artist and title.
/// </summary>
public static class AppRulesEndpoints
{
    public static void MapAppRules(this RouteGroupBuilder api)
    {
        api.MapGet("/rules", async (IDbContextFactory<AppDbContext> dbFactory, SettingsService settings, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var rules = await db.ArtistRules.AsNoTracking().OrderBy(r => r.Kind).ThenBy(r => r.Pattern).ToListAsync(ct);
            var sources = await db.SourceProfiles.AsNoTracking().OrderBy(p => p.Name).ToListAsync(ct);
            return AppApiEndpoints.Json(new RulesDto(rules.Select(Dto).ToList(), (await settings.GetAsync(ct)).ArtistSplitters, sources.Select(Dto).ToList()));
        });

        api.MapPost("/rules/artist", async (ArtistRuleRequest body, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            if (Kind(body.Kind) is not { } kind) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, $"Unknown kind: {body.Kind}");
            if (string.IsNullOrWhiteSpace(body.Pattern)) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Der Künstler fehlt.");
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            ArtistRule rule;
            if (body.Id is { } id)
            {
                if (await db.ArtistRules.FindAsync([id], ct) is not { } existing) return AppApiEndpoints.NotFound("Rule");
                rule = existing;
            }
            else
            {
                rule = new ArtistRule { Pattern = "" };
                db.ArtistRules.Add(rule);
            }

            rule.Kind = kind;
            rule.Pattern = body.Pattern.Trim();
            rule.Replacement = string.IsNullOrWhiteSpace(body.Replacement) ? null : body.Replacement.Trim();
            rule.Comment = string.IsNullOrWhiteSpace(body.Comment) ? null : body.Comment.Trim();
            await db.SaveChangesAsync(ct);
            return AppApiEndpoints.Json(Dto(rule));
        });

        api.MapDelete("/rules/artist/{id:int}", async (int id, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var deleted = await db.ArtistRules.Where(r => r.Id == id).ExecuteDeleteAsync(ct);
            return deleted == 0 ? AppApiEndpoints.NotFound("Rule") : Results.NoContent();
        });

        // The separators as a whole list (order kept; spaces count, so they are not trimmed).
        api.MapPut("/rules/splitters", async (SplittersRequest body, SettingsService settings, CancellationToken ct) =>
        {
            // Missing is not "none": an empty list would change every file's rules version.
            if (body.Splitters == null) return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "splitters is required");
            var splitters = body.Splitters.Where(s => !string.IsNullOrEmpty(s)).Distinct(StringComparer.Ordinal).ToList();
            var copy = await settings.GetCopyAsync(ct);
            copy.ArtistSplitters = splitters;
            await settings.SaveAsync(copy, ct);
            return AppApiEndpoints.Json(splitters);
        });

        api.MapPost("/rules/sources", async (SourceProfileRequest body, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            if (string.IsNullOrWhiteSpace(body.Name) || string.IsNullOrWhiteSpace(body.FolderName))
                return AppApiEndpoints.Error(StatusCodes.Status400BadRequest, "Name und Unterordner sind Pflichtfelder.");
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            SourceProfile profile;
            if (body.Id is { } id)
            {
                if (await db.SourceProfiles.FindAsync([id], ct) is not { } existing) return AppApiEndpoints.NotFound("Source");
                profile = existing;
            }
            else
            {
                profile = new SourceProfile { Name = "", FolderName = "" };
                db.SourceProfiles.Add(profile);
            }

            profile.Name = body.Name.Trim();
            profile.FolderName = body.FolderName.Trim();
            profile.Enabled = body.Enabled;
            profile.SplitCommaWithoutSpace = body.SplitCommaWithoutSpace;
            profile.TrimTrackTotal = body.TrimTrackTotal;
            profile.DropPlaylistAlbum = body.DropPlaylistAlbum;
            profile.DeleteTags = (body.DeleteTags ?? []).Select(t => t.Trim()).Where(t => t.Length > 0).Distinct().ToList();
            await db.SaveChangesAsync(ct);
            return AppApiEndpoints.Json(Dto(profile));
        });

        api.MapDelete("/rules/sources/{id:int}", async (int id, IDbContextFactory<AppDbContext> dbFactory, CancellationToken ct) =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(ct);
            var deleted = await db.SourceProfiles.Where(p => p.Id == id).ExecuteDeleteAsync(ct);
            return deleted == 0 ? AppApiEndpoints.NotFound("Source") : Results.NoContent();
        });

        // What the rules make of an artist and a title without MusicBrainz credits; nothing is saved.
        api.MapPost("/rules/test", async (RuleTestRequest body, SettingsService settings, CancellationToken ct) =>
        {
            var tags = TaggingRules.Apply(new TagSet { Artist = body.Artist, Title = body.Title, Album = "Album" },
                await settings.GetArtistRulesAsync(ct), (await settings.GetAsync(ct)).ConvertPunctuation);
            return AppApiEndpoints.Json(new RuleTestDto(tags.Artist, tags.Artists, tags.Title, tags.Remixer, PathBuilder.Build(tags)));
        });
    }

    private static ArtistRuleKind? Kind(string? kind) => kind switch
    {
        "forceSplit" => ArtistRuleKind.ForceSplit,
        "forceReplace" => ArtistRuleKind.ForceReplace,
        "noSplit" => ArtistRuleKind.NoSplit,
        _ => null,
    };

    private static ArtistRuleDto Dto(ArtistRule r) =>
        new(r.Id, char.ToLowerInvariant(r.Kind.ToString()[0]) + r.Kind.ToString()[1..], r.Pattern, r.Replacement, r.Comment);

    private static SourceProfileDto Dto(SourceProfile p) =>
        new(p.Id, p.Name, p.FolderName, p.Enabled, p.SplitCommaWithoutSpace, p.TrimTrackTotal, p.DropPlaylistAlbum, p.DeleteTags);
}
