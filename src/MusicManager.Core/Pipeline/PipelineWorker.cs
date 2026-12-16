using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using MusicManager.Core.Data;

namespace MusicManager.Core.Pipeline;

/// <summary>Processes the work queue sequentially; re-queues unfinished work on startup.</summary>
public sealed class PipelineWorker(
    WorkQueue queue,
    MatchingPipeline pipeline,
    IDbContextFactory<AppDbContext> dbFactory,
    ILogger<PipelineWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        await RequeuePendingAsync(stoppingToken);

        await foreach (var item in queue.ReadAllAsync(stoppingToken))
        {
            try
            {
                switch (item.Kind)
                {
                    case WorkKind.ProcessGroup:
                        await pipeline.ProcessGroupAsync(item.Id, stoppingToken);
                        break;
                    case WorkKind.WriteFile:
                        await pipeline.WriteFileAsync(item.Id, stoppingToken);
                        break;
                }
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception ex)
            {
                logger.LogError(ex, "Work item {Item} failed", item);
            }
        }
    }

    private async Task RequeuePendingAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var groups = await db.Files.Where(f => f.Status == FileStatus.Queued).Select(f => f.GroupId).Distinct().ToListAsync(ct);
        foreach (var g in groups)
            queue.Enqueue(new WorkItem(WorkKind.ProcessGroup, g));

        var approved = await db.Files.Where(f => f.Status == FileStatus.Approved).Select(f => f.Id).ToListAsync(ct);
        foreach (var id in approved)
            queue.Enqueue(new WorkItem(WorkKind.WriteFile, id));
    }
}

/// <summary>
/// Once after the start: the AI's yes/no for the best candidate of every file in the review queue that has none yet (files
/// from before the check existed, or whose check failed). Runs beside <see cref="PipelineWorker"/>, not in its queue, so
/// new inbox files and approved files are not held up behind hundreds of AI requests.
/// </summary>
public sealed class CandidateCheckService(MatchingPipeline pipeline, PipelineNotifier notifier, ILogger<CandidateCheckService> logger)
    : BackgroundService
{
    private const int MaxFailuresInARow = 3;

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        try
        {
            var failures = 0;
            foreach (var id in await pipeline.PendingCandidateChecksAsync(stoppingToken))
            {
                try
                {
                    failures = await pipeline.CheckCandidateAsync(id, stoppingToken) ? 0 : failures + 1;
                }
                catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
                {
                    // One file (the database busy, the row gone meanwhile) must not leave all the others without an answer.
                    logger.LogWarning(ex, "AI check of file {Id} failed", id);
                    failures++;
                }

                // The AI keeps failing (key, quota, outage): stop instead of one failing request per file; the next start tries again.
                if (failures >= MaxFailuresInARow)
                {
                    logger.LogWarning("AI check of the review queue stopped after {Count} failures in a row", failures);
                    break;
                }
            }
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
        {
        }
        catch (Exception ex)
        {
            logger.LogError(ex, "AI check of the review queue failed");
        }
        finally
        {
            notifier.SetCheckActivity(null);
        }
    }
}

/// <summary>Deletes trash folders older than the retention period once a day.</summary>
public sealed class TrashCleanupService(Storage storage, SettingsService settings, ILogger<TrashCleanupService> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                var retention = (await settings.GetAsync(stoppingToken)).TrashRetentionDays;
                if (retention > 0 && Directory.Exists(storage.TrashRoot))
                {
                    foreach (var dir in Directory.GetDirectories(storage.TrashRoot))
                    {
                        if (DateTime.TryParseExact(Path.GetFileName(dir), "yyyy-MM-dd", null, System.Globalization.DateTimeStyles.None, out var date)
                            && date < DateTime.Today.AddDays(-retention))
                        {
                            logger.LogInformation("Deleting trash folder {Dir}", dir);
                            Directory.Delete(dir, true);
                        }
                    }
                }
            }
            catch (Exception ex)
            {
                logger.LogError(ex, "Trash cleanup failed");
            }

            await Task.Delay(TimeSpan.FromHours(6), stoppingToken);
        }
    }
}
