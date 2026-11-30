using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using MusicManager.Core.Data;
using MusicManager.Core.Model;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The duplicates page in the app.</summary>
public class AppDuplicatesTests
{
    [Fact]
    public async Task DuplicatesAreListedWithTheirMatchesAndBadDecisionsRefused()
    {
        using var app = new SubsonicTestHost();
        int id;
        await using (var db = await app.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync())
        {
            var file = new TrackFile
            {
                RelativePath = "dl/a.m4a", Group = new InboxGroup { RelativeFolder = "dl", Open = false }, Status = FileStatus.Duplicate,
                FinalTags = new TagSet { Title = "A", Artist = "X" }, Codec = "aac", BitrateKbps = 256,
                Duplicates =
                [
                    new DuplicateMatch
                    {
                        LibraryEntryId = 5, RelativePath = "X/Album/a.m4a", Kind = DuplicateKind.Duplicate, Reason = "Gleiche Aufnahme",
                        SameAudio = true, AudioSimilarity = 0.995, AudioWeakest = 0.99, AudioLengthGap = 0, Codec = "aac", BitrateKbps = 128,
                    },
                    new DuplicateMatch { LibraryEntryId = 6, RelativePath = "X/Live/a.m4a", Kind = DuplicateKind.OtherVersion, Reason = "Live" },
                ],
            };
            db.Files.Add(file);
            await db.SaveChangesAsync();
            id = file.Id;
        }

        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);
        var page = await client.GetFromJsonAsync<JsonElement>("/api/v1/duplicates");
        Assert.Equal(98, page.GetProperty("defaultPercent").GetInt32());
        var dup = Assert.Single(page.GetProperty("files").EnumerateArray());
        Assert.True(dup.GetProperty("safeToDiscard").GetBoolean());
        Assert.Equal(100, dup.GetProperty("audioPercent").GetInt32());
        Assert.Equal(["duplicate", "otherVersion"], dup.GetProperty("matches").EnumerateArray().Select(m => m.GetProperty("kind").GetString()));

        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync($"/api/v1/duplicates/{id}/resolve", new { decision = "both" })).StatusCode);
        // Keeping the new file needs the library file it replaces; another version is no duplicate.
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync($"/api/v1/duplicates/{id}/resolve", new { decision = "keepNew", libraryEntryId = 6 })).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await client.PostAsJsonAsync("/api/v1/duplicates/999/resolve", new { decision = "keepBoth" })).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/duplicates/discard-similar", new { fileIds = new[] { id }, percent = 20 })).StatusCode);
    }
}
