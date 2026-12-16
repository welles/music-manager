using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Core.Pipeline;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The review queue and the file page in the app.</summary>
public class AppReviewTests
{
    private static async Task<(SubsonicTestHost App, HttpClient Client, int FileId)> StartAsync()
    {
        var app = new SubsonicTestHost();
        int id;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var group = new InboxGroup { RelativeFolder = "dl", Open = false };
            var file = new TrackFile
            {
                RelativePath = "dl/a.m4a", Group = group, Status = FileStatus.NeedsReview, StatusReason = "Zwei Releases gleich gut",
                OriginalTags = new TagSet { Title = "A", Artist = "X" },
                Candidates =
                [
                    new ReleaseCandidate
                    {
                        RecordingId = "rec-1", RecordingTitle = "A", RecordingArtist = "X", Score = 80, MaxScore = 100,
                        Release = new ReleaseAppearance { ReleaseId = "rel-1", Title = "Album", Date = "2020", Country = "DE", PrimaryType = "Album" },
                    },
                ],
                ExternalMatches = [new ExternalMatch { Source = "deezer", Id = "9", Title = "A", Artists = ["X"], Album = "Album", Score = 1 }],
            };
            db.Files.Add(file);
            db.Files.Add(new TrackFile { RelativePath = "dl/b.m4a", Group = group, Status = FileStatus.Done });
            await db.SaveChangesAsync();
            id = file.Id;
        }

        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        return (app, client, id);
    }

    [Fact]
    public async Task TheQueueListsOpenFilesWithTheirBestChoice()
    {
        var (app, client, id) = await StartAsync();
        using var _ = app;
        var queue = await client.GetFromJsonAsync<JsonElement>("/api/v1/review");
        var file = Assert.Single(queue.GetProperty("files").EnumerateArray());
        Assert.Equal(id, file.GetProperty("id").GetInt32());
        Assert.Equal("needsReview", file.GetProperty("status").GetString());
        Assert.Equal("Album", file.GetProperty("bestCandidate").GetProperty("release").GetString());
        Assert.Equal("Deezer", file.GetProperty("bestExternal").GetProperty("sourceName").GetString());
        // A 100 % Deezer match without any MusicBrainz candidate counts as "perfect" only then; this file has one.
        Assert.Equal(JsonValueKind.Number, queue.GetProperty("perfect").GetProperty("deezer").ValueKind);
        // No AI answer yet: the file does not count for the score button, and shows no check.
        Assert.Empty(queue.GetProperty("scores").EnumerateArray());
        Assert.True(!file.TryGetProperty("aiCheck", out var check) || check.ValueKind == JsonValueKind.Null);
        Assert.Equal(ReviewService.DefaultMinCandidateScore, queue.GetProperty("defaultMinScore").GetDouble());

        var detail = await client.GetFromJsonAsync<JsonElement>($"/api/v1/files/{id}");
        Assert.True(detail.GetProperty("open").GetBoolean());
        Assert.False(detail.GetProperty("canApprove").GetBoolean());
        Assert.Equal("rec-1/rel-1", detail.GetProperty("candidates")[0].GetProperty("key").GetString());
        Assert.Equal("deezer:9", detail.GetProperty("externalMatches")[0].GetProperty("key").GetString());
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync("/api/v1/files/999")).StatusCode);
    }

    [Fact]
    public async Task WrongChoicesAreRefusedAndDiscardTakesTheFileOut()
    {
        var (app, client, id) = await StartAsync();
        using var _ = app;
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync($"/api/v1/files/{id}/choose", new { })).StatusCode);
        var missing = await client.PostAsJsonAsync($"/api/v1/files/{id}/preview", new { candidateKey = "nope" });
        Assert.Equal(HttpStatusCode.Conflict, missing.StatusCode);
        // Only filed songs can be rebooked.
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync($"/api/v1/files/{id}/rebook", new { candidateKey = "rec-1/rel-1" })).StatusCode);

        // No chosen candidate yet: nothing to approve.
        var approve = await client.PostAsync($"/api/v1/files/{id}/approve", null);
        Assert.Equal(HttpStatusCode.Conflict, approve.StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsync("/api/v1/files/999/retry", null)).StatusCode);

        Assert.Equal(HttpStatusCode.NoContent, (await client.PostAsync($"/api/v1/files/{id}/discard", null)).StatusCode);
        // Discarded: no decision any more, also not from a selection the app still holds.
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsync($"/api/v1/files/{id}/discard", null)).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsync($"/api/v1/files/{id}/retry", null)).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/api/v1/review/external", new { fileIds = new[] { id } })).StatusCode);
        var queue = await client.GetFromJsonAsync<JsonElement>("/api/v1/review");
        Assert.Empty(queue.GetProperty("files").EnumerateArray());
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/review/perfect", new { source = "napster" })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/review/scored", new { minScore = -1 })).StatusCode);
        // Without (or with a misspelled) minScore nothing starts: it must not mean "from 0 points".
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/review/scored", new { min_score = 120 })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/review/release", new { fileIds = Array.Empty<int>(), releaseId = "" })).StatusCode);
    }

    [Fact]
    public async Task TheScoreButtonTakesOnlyFilesWithEnoughPointsAndTheAisYes()
    {
        using var app = new SubsonicTestHost();
        const string release = "11111111-1111-1111-1111-111111111111";
        const string recording = "22222222-2222-2222-2222-222222222222";
        // No network: the release comes from the cache, and nothing else is looked up (no genres, artist names or translations).
        app.Get<MusicManager.Core.Services.MusicBrainzService>().SeedRelease(new ReleaseDetail
        {
            ReleaseId = release, Title = "Album", Date = "2020-01-01", Country = "DE", Status = "Official", PrimaryType = "Album",
            Credits = [new CreditPart("a1", "X", "X", "")],
            Media = [new MediumDetail { Position = 1, Format = "Digital Media", Tracks = [new TrackDetail { TrackId = "t1", RecordingId = recording, Position = 1, Title = "Song" }] }],
        });
        var settingsService = app.Get<SettingsService>();
        var settings = await settingsService.GetCopyAsync();
        settings.UseGenres = false;
        settings.ArtistLocale = "";
        settings.TranslateForeignTitles = false;
        await settingsService.SaveAsync(settings);

        var ids = new Dictionary<string, int>();
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var group = new InboxGroup { RelativeFolder = "dl", Open = false };
            TrackFile File(string name, double score, bool? fits, string checkedRelease = release) => new()
            {
                RelativePath = $"dl/{name}.m4a", Group = group, Status = FileStatus.NeedsReview,
                Candidates =
                [
                    new ReleaseCandidate
                    {
                        RecordingId = recording, RecordingTitle = "Song", RecordingArtist = "X", Score = score, MaxScore = 164,
                        Release = new ReleaseAppearance { ReleaseId = release, Title = "Album" },
                    },
                ],
                AiCandidateCheck = fits is { } yes
                    ? new AiDecisionRecord { Decision = yes ? "confirm" : "reject", ReleaseId = checkedRelease, RecordingId = recording, Accepted = yes }
                    : null,
            };
            var files = new Dictionary<string, TrackFile>
            {
                ["taken"] = File("taken", 140, true),
                ["aiNo"] = File("aiNo", 160, false),
                ["tooLow"] = File("tooLow", 110, true),
                ["unchecked"] = File("unchecked", 150, null),
                ["otherCandidate"] = File("otherCandidate", 150, true, checkedRelease: "33333333-3333-3333-3333-333333333333"),
            };
            db.Files.AddRange(files.Values);
            await db.SaveChangesAsync();
            foreach (var (name, f) in files) ids[name] = f.Id;
        }

        var queued = app.Get<WorkQueue>().Count;
        var (applied, problems) = await app.Get<ReviewService>().ApplyScoredCandidatesAsync(120);

        Assert.Empty(problems);
        Assert.Equal(1, applied);
        Assert.Equal(queued + 1, app.Get<WorkQueue>().Count);
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var byId = await db.Files.AsNoTracking().ToDictionaryAsync(f => f.Id);
            var taken = byId[ids["taken"]];
            Assert.Equal(FileStatus.Approved, taken.Status);
            Assert.Equal($"{recording}/{release}", taken.SelectedCandidateKey);
            Assert.Equal(DecisionSource.Ai, taken.Decision);
            Assert.Equal("Album", taken.FinalTags?.Album);
            foreach (var name in new[] { "aiNo", "tooLow", "unchecked", "otherCandidate" })
            {
                Assert.Equal(FileStatus.NeedsReview, byId[ids[name]].Status);
                Assert.Null(byId[ids[name]].SelectedCandidateKey);
            }
        }
    }
}
