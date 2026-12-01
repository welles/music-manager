using System.Text.Json;
using Microsoft.Extensions.Options;
using MusicManager.Core.Configuration;

namespace MusicManager.Web.AppApi;

/// <summary>
/// The Android app the image brings along: <c>music-manager.apk</c> and <c>version.json</c>
/// (<c>{"versionCode": 12, "versionName": "a1b2c3d", "changes": [...]}</c>), built by CI from the same commit as the server. The app
/// compares the version with its own and offers the update; the web app links the APK for the first install.
/// </summary>
public sealed class AppRelease(IOptions<MusicManagerOptions> options, IWebHostEnvironment environment)
{
    public const string ApkName = "music-manager.apk";
    public const string VersionName = "version.json";

    private string Folder => options.Value.AppApkPath is { Length: > 0 } path ? path : Path.Combine(environment.ContentRootPath, "android");

    public string ApkPath => Path.Combine(Folder, ApkName);

    /// <summary>The version of the APK, or null when there is none (local build, or CI without signing key).</summary>
    public AppReleaseDto? Get()
    {
        var apk = new FileInfo(ApkPath);
        var version = Path.Combine(Folder, VersionName);
        if (!apk.Exists || !File.Exists(version)) return null;
        try
        {
            using var doc = JsonDocument.Parse(File.ReadAllText(version));
            var root = doc.RootElement;
            // "changes" (newer CI builds): [{"versionCode": 12, "text": "…"}], newest first.
            var changes = root.TryGetProperty("changes", out var list) && list.ValueKind == JsonValueKind.Array
                ? list.EnumerateArray().Select(c => new AppChangeDto(c.GetProperty("versionCode").GetInt32(), c.GetProperty("text").GetString() ?? ""))
                    .Where(c => c.Text.Length > 0).ToList()
                : null;
            return new AppReleaseDto(root.GetProperty("versionCode").GetInt32(), root.GetProperty("versionName").GetString() ?? "", apk.Length, changes);
        }
        catch (Exception e) when (e is JsonException or KeyNotFoundException or InvalidOperationException or FormatException or IOException
                                     or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
