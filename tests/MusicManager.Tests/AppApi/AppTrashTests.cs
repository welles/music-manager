using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using MusicManager.Tests.Subsonic;

namespace MusicManager.Tests.AppApi;

/// <summary>The trash in the app.</summary>
public class AppTrashTests
{
    [Fact]
    public async Task TheTrashIsListedAndADayOrAllCanBeDeleted()
    {
        using var app = new SubsonicTestHost();
        var trash = Path.Combine(app.Root, "trash");
        Directory.CreateDirectory(Path.Combine(trash, "2026-11-29", "Album"));
        await File.WriteAllBytesAsync(Path.Combine(trash, "2026-11-29", "Album", "a.m4a"), new byte[100]);
        Directory.CreateDirectory(Path.Combine(trash, "2026-11-30"));
        await File.WriteAllBytesAsync(Path.Combine(trash, "2026-11-30", "b.m4a"), new byte[50]);
        var client = app.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", SubsonicTestHost.AppKey);

        var listing = await client.GetFromJsonAsync<JsonElement>("/api/v1/trash");
        Assert.Equal(2, listing.GetProperty("files").GetInt32());
        Assert.Equal(150, listing.GetProperty("size").GetInt64());
        var days = listing.GetProperty("folders").EnumerateArray().ToList();
        Assert.Equal(2, days.Count);
        Assert.Contains(days, d => d.GetProperty("date").GetString() == "2026-11-29" && d.GetProperty("entries")[0].GetProperty("isDirectory").GetBoolean());

        Assert.Equal(HttpStatusCode.BadRequest, (await client.PostAsJsonAsync("/api/v1/trash/folder/delete", new { name = "" })).StatusCode);
        var day = await client.PostAsJsonAsync("/api/v1/trash/folder/delete", new { name = "2026-11-29" });
        Assert.Equal(1, (await day.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("files").GetInt32());
        Assert.False(Directory.Exists(Path.Combine(trash, "2026-11-29")));
        // A name that is not a folder of the trash deletes nothing.
        var outside = await client.PostAsJsonAsync("/api/v1/trash/folder/delete", new { name = "../music" });
        Assert.Equal(0, (await outside.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("files").GetInt32());

        var empty = await client.PostAsync("/api/v1/trash/empty", null);
        Assert.Equal(50, (await empty.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("size").GetInt64());
        Assert.Empty(Directory.EnumerateFileSystemEntries(trash));
        Assert.True(Directory.Exists(trash));
    }
}
