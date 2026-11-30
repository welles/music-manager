using MusicManager.Core.Pipeline;

namespace MusicManager.Web.AppApi;

/// <summary>The maintenance jobs of the settings page and how far they are; <c>ReplayGainMissing</c>: songs without the tag.</summary>
public sealed record MaintenanceDto(AlbumCoverState Covers, ImageSquareState Squares, ReplayGainState ReplayGain, int ReplayGainMissing);

/// <summary>
/// The maintenance actions of the web page "Einstellungen" in the app: load missing album covers, cut images to squares
/// (and make the thumbnails), measure the library's loudness. Each runs in the background, one at a time.
/// </summary>
public static class AppMaintenanceEndpoints
{
    public static void MapAppMaintenance(this RouteGroupBuilder api)
    {
        api.MapGet("/maintenance", async (AlbumCoverService covers, ImageSquareService squares, ReplayGainService gains, CancellationToken ct) =>
            AppApiEndpoints.Json(new MaintenanceDto(covers.State, squares.State, gains.State, await gains.CountMissingAsync(ct))));

        api.MapPost("/maintenance/covers", (AlbumCoverService covers) =>
            covers.StartBackfill() ? Results.Accepted() : AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Album-Cover werden bereits geladen."));

        api.MapPost("/maintenance/squares", (ImageSquareService squares) =>
            squares.Start() ? Results.Accepted() : AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Bilder werden bereits zugeschnitten."));

        api.MapPost("/maintenance/replaygain", (ReplayGainService gains) =>
            gains.Start() ? Results.Accepted() : AppApiEndpoints.Error(StatusCodes.Status409Conflict, "Die Lautstärke wird bereits gemessen."));
    }
}
