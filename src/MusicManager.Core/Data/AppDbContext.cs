using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.ChangeTracking;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Microsoft.EntityFrameworkCore.Storage.ValueConversion;

namespace MusicManager.Core.Data;

public sealed class AppDbContext(DbContextOptions<AppDbContext> options) : DbContext(options)
{
    public DbSet<InboxGroup> Groups => Set<InboxGroup>();
    public DbSet<TrackFile> Files => Set<TrackFile>();
    public DbSet<FileEvent> Events => Set<FileEvent>();
    public DbSet<ArtistRule> ArtistRules => Set<ArtistRule>();
    public DbSet<SourceProfile> SourceProfiles => Set<SourceProfile>();
    public DbSet<SettingsEntry> Settings => Set<SettingsEntry>();
    public DbSet<LibraryEntry> Library => Set<LibraryEntry>();
    public DbSet<ArtistImage> ArtistImages => Set<ArtistImage>();
    public DbSet<DismissedDuplicateGroup> DismissedDuplicates => Set<DismissedDuplicateGroup>();
    public DbSet<PushSubscription> PushSubscriptions => Set<PushSubscription>();
    public DbSet<Star> Stars => Set<Star>();
    public DbSet<Rating> Ratings => Set<Rating>();
    public DbSet<PlayStat> PlayStats => Set<PlayStat>();
    public DbSet<Playlist> Playlists => Set<Playlist>();
    public DbSet<PlaylistEntry> PlaylistEntries => Set<PlaylistEntry>();
    public DbSet<SpotifyAccount> SpotifyAccounts => Set<SpotifyAccount>();
    public DbSet<SpotifyPlaylist> SpotifyPlaylists => Set<SpotifyPlaylist>();
    public DbSet<SpotifyPlaylistTrack> SpotifyPlaylistTracks => Set<SpotifyPlaylistTrack>();
    public DbSet<SongReport> SongReports => Set<SongReport>();
    public DbSet<PlayEvent> PlayEvents => Set<PlayEvent>();
    public DbSet<AudioAnalysis> AudioAnalyses => Set<AudioAnalysis>();
    public DbSet<CompletenessCheck> CompletenessChecks => Set<CompletenessCheck>();

    protected override void ConfigureConventions(ModelConfigurationBuilder configurationBuilder)
    {
        // SQLite cannot order by DateTimeOffset; store as ticks (UTC) instead.
        configurationBuilder.Properties<DateTimeOffset>().HaveConversion<DateTimeOffsetToBinaryConverter>();
        configurationBuilder.Properties<DateTimeOffset?>().HaveConversion<DateTimeOffsetToBinaryConverter>();
    }

    protected override void OnModelCreating(ModelBuilder b)
    {
        b.Entity<InboxGroup>(e =>
        {
            e.HasIndex(x => x.RelativeFolder);
            e.HasMany(x => x.Files).WithOne(x => x.Group).HasForeignKey(x => x.GroupId);
        });

        b.Entity<TrackFile>(e =>
        {
            e.HasIndex(x => x.Status);
            e.HasIndex(x => x.RelativePath);
            e.Property(x => x.Status).HasConversion<string>();
            e.Property(x => x.Decision).HasConversion<string>();
            e.Json(x => x.OriginalTags);
            e.Json(x => x.OriginalFields);
            e.Json(x => x.CleanedTags);
            e.Json(x => x.FinalTags);
            e.Json(x => x.Candidates);
            e.Json(x => x.AiDecision);
            e.Json(x => x.AiCandidateCheck);
            e.Json(x => x.AiSuggestion);
            e.Json(x => x.ExternalMatches);
            e.Json(x => x.Duplicates);
            e.Property(x => x.DuplicateDecision).HasConversion<string>();
            e.HasMany(x => x.Events).WithOne().HasForeignKey(x => x.TrackFileId).OnDelete(DeleteBehavior.Cascade);
        });

        b.Entity<DismissedDuplicateGroup>(e => e.HasIndex(x => x.Key).IsUnique());
        b.Entity<ArtistImage>(e => e.HasIndex(x => x.Key).IsUnique());
        b.Entity<PushSubscription>(e => e.HasIndex(x => x.Endpoint).IsUnique());

        b.Entity<LibraryEntry>(e =>
        {
            e.Json(x => x.Artists);
            e.Json(x => x.AlbumArtists);
            e.Json(x => x.Genres);
            e.Json(x => x.MbArtistIds);
            e.Json(x => x.MbAlbumArtistIds);
            e.Json(x => x.ReleaseTypes);
            e.HasIndex(x => x.RelativePath).IsUnique();
            e.HasIndex(x => x.SongId).IsUnique();
            e.HasIndex(x => x.MbRecordingId);
            e.HasIndex(x => x.DurationSeconds);
        });

        // User data of the Subsonic API, keyed by public catalog IDs (no foreign keys to the library:
        // it outlives files that are missing for a while).
        b.Entity<Star>(e => e.HasKey(x => x.ItemId));
        b.Entity<Rating>(e => e.HasKey(x => x.ItemId));
        b.Entity<PlayStat>(e => e.HasKey(x => x.SongId));
        b.Entity<AudioAnalysis>(e =>
        {
            e.HasKey(x => x.SongId);
            e.Json(x => x.Genres);
        });
        b.Entity<CompletenessCheck>(e =>
        {
            e.HasKey(x => x.SongId);
            e.Property(x => x.Verdict).HasConversion<string>();
        });
        b.Entity<Playlist>(e => e.HasMany(x => x.Entries).WithOne().HasForeignKey(x => x.PlaylistId).OnDelete(DeleteBehavior.Cascade));
        b.Entity<PlaylistEntry>(e => e.HasIndex(x => new { x.PlaylistId, x.Position }));

        b.Entity<SpotifyPlaylist>(e =>
        {
            e.HasIndex(x => x.SpotifyId).IsUnique();
            e.HasMany(x => x.Tracks).WithOne().HasForeignKey(x => x.PlaylistId).OnDelete(DeleteBehavior.Cascade);
        });
        b.Entity<SpotifyPlaylistTrack>(e =>
        {
            e.Json(x => x.Artists);
            e.HasIndex(x => new { x.PlaylistId, x.Position });
        });

        b.Entity<SongReport>(e => e.HasIndex(x => new { x.SongId, x.ResolvedAt }));
        b.Entity<PlayEvent>(e =>
        {
            e.HasIndex(x => x.At);
            e.HasIndex(x => new { x.SongId, x.At });
        });

        b.Entity<FileEvent>(e => e.Property(x => x.Level).HasConversion<string>());
        b.Entity<ArtistRule>(e => e.Property(x => x.Kind).HasConversion<string>());
        b.Entity<SourceProfile>(e => e.Json(x => x.DeleteTags));
    }
}

internal static class JsonPropertyExtensions
{
    private static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.General);

    /// <summary>Empty list for collection properties, null otherwise.</summary>
    private static T Empty<T>() =>
        typeof(T).IsGenericType && typeof(T).GetGenericTypeDefinition() == typeof(List<>) ? (T)Activator.CreateInstance(typeof(T))! : default!;

    public static void Json<TEntity, TProp>(this EntityTypeBuilder<TEntity> e, System.Linq.Expressions.Expression<Func<TEntity, TProp>> prop)
        where TEntity : class
    {
        e.Property(prop)
            .HasConversion(
                v => JsonSerializer.Serialize(v, Options),
                // Columns added by a migration start out empty for existing rows.
                s => string.IsNullOrEmpty(s) ? Empty<TProp>() : JsonSerializer.Deserialize<TProp>(s, Options)!,
                new ValueComparer<TProp>(
                    (a, c) => JsonSerializer.Serialize(a, Options) == JsonSerializer.Serialize(c, Options),
                    v => JsonSerializer.Serialize(v, Options).GetHashCode(),
                    v => JsonSerializer.Deserialize<TProp>(JsonSerializer.Serialize(v, Options), Options)!));
    }
}
