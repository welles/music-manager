namespace MusicManager.Core.Configuration;

/// <summary>
/// Static configuration taken from appsettings / environment variables (prefix <c>MusicManager__</c>).
/// Everything that should be editable at runtime lives in <see cref="AppSettings"/> instead.
/// </summary>
public sealed class MusicManagerOptions
{
    public const string Section = "MusicManager";

    /// <summary>Folder that receives new files. Mounted as a volume in Docker.</summary>
    public string InboxPath { get; set; } = "/inbox";

    /// <summary>Music library root. Mounted as a volume in Docker.</summary>
    public string LibraryPath { get; set; } = "/music";

    /// <summary>Folder for replaced or discarded files (instead of deleting them).</summary>
    public string TrashPath { get; set; } = "/trash";

    /// <summary>Database, work files and other application state.</summary>
    public string DataPath { get; set; } = "/data";

    /// <summary>AcoustID application API key (https://acoustid.org/new-application).</summary>
    public string? AcoustIdApiKey { get; set; }

    /// <summary>Anthropic API key; AI features stay disabled without it.</summary>
    public string? AnthropicApiKey { get; set; }

    /// <summary>Spotify app (client credentials) for the fallback search; optional.</summary>
    public string? SpotifyClientId { get; set; }

    public string? SpotifyClientSecret { get; set; }

    /// <summary>
    /// YouTube Data API key (Google Cloud, "YouTube Data API v3"); optional. With it, YouTube links in a file's tags
    /// become a tag suggestion (the AI splits video title, channel and description into artist, title and album).
    /// </summary>
    public string? YouTubeApiKey { get; set; }

    /// <summary>
    /// Address Spotify sends the login back to; must be registered with the app in the Spotify dashboard. Empty = worked
    /// out from the request (<c>https://&lt;host&gt;/spotify/callback</c>).
    /// </summary>
    public string? SpotifyRedirectUri { get; set; }

    /// <summary>Contact (mail address or URL) sent in the MusicBrainz User-Agent.</summary>
    public string MusicBrainzContact { get; set; } = "https://github.com/welles/music-manager";

    /// <summary>MusicBrainz server, e.g. for a local mirror. Empty = musicbrainz.org.</summary>
    public string? MusicBrainzServer { get; set; }

    /// <summary>
    /// API key for the OpenSubsonic API (<c>/rest</c>, apiKey authentication). Without a key every
    /// authenticated call fails, so the API is effectively off.
    /// </summary>
    public string? SubsonicApiKey { get; set; }

    /// <summary>
    /// API key of the Android app's own API (<c>/api/v1</c>, sent as <c>Authorization: Bearer …</c>). Separate from
    /// <see cref="SubsonicApiKey"/>, so either can be replaced alone. Without a key the API is off.
    /// </summary>
    public string? AppApiKey { get; set; }

    /// <summary>
    /// Folder with the Android app's APK (<c>music-manager.apk</c>) and its version (<c>version.json</c>), which the
    /// image brings along. Empty = <c>android</c> next to the app.
    /// </summary>
    public string? AppApkPath { get; set; }

    /// <summary>Last.fm API key (https://www.last.fm/api/account/create) – genre fallback when MusicBrainz has none.</summary>
    public string? LastFmApiKey { get; set; }

    /// <summary>
    /// MusicFab.Manager (the manager in the MusicFab container, github.com/welles/fab-containers), e.g.
    /// <c>http://musicfab:5810</c>; optional. With it and <see cref="MusicFabApiKey"/>, tracks, albums and playlists
    /// can be requested from MusicFab, which downloads them into the inbox's <c>musicfab/</c> folder.
    /// </summary>
    public string? MusicFabUrl { get; set; }

    /// <summary>API key of MusicFab.Manager (its <c>FAB_API_KEY</c>).</summary>
    public string? MusicFabApiKey { get; set; }

    /// <summary>
    /// Client ID of a Cloudflare Access service token, sent as <c>CF-Access-Client-Id</c> when MusicFab.Manager is
    /// reached through Cloudflare Access (e.g. <c>https://musicfab.example.com</c>); optional.
    /// </summary>
    public string? MusicFabAccessClientId { get; set; }

    /// <summary>Client secret of that service token, sent as <c>CF-Access-Client-Secret</c>.</summary>
    public string? MusicFabAccessClientSecret { get; set; }

    /// <summary>
    /// Size limit of the cache of finished transcodes (<c>&lt;data&gt;/cache/transcodes</c>) in MB; 0 turns it off.
    /// At 128 kbit/s a song takes about 4 MB, so 2 GB hold some 500 songs.
    /// </summary>
    public int TranscodeCacheMb { get; set; } = 2048;

    public string FfmpegPath { get; set; } = "ffmpeg";
    public string FfprobePath { get; set; } = "ffprobe";
    public string FpcalcPath { get; set; } = "fpcalc";

    public string DatabasePath => Path.Combine(DataPath, "musicmanager.db");
    public string WorkPath => Path.Combine(DataPath, "work");
}
