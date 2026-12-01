using MusicManager.Core.Catalog;
using MusicManager.Core.Data;

namespace MusicManager.Tests;

public class ArtistLineCatalogTests
{
    [Fact]
    public void Shows_bullets_but_keeps_the_tag_spelling_for_ids_and_search()
    {
        var entry = new LibraryEntry
        {
            Id = 1, SongId = "s1", RelativePath = "A/x.flac", Title = "X", Album = "Al",
            Artist = "A & B", Artists = ["A", "B"], AlbumArtist = "A & B", AlbumArtists = ["A", "B"],
        };
        var catalog = CatalogSnapshot.Build([entry], 1);
        var song = Assert.Single(catalog.Songs);

        Assert.Equal("A • B", song.ArtistLine);
        Assert.Equal("A • B", song.AlbumArtistLine);
        Assert.Equal("A • B", song.Album.ArtistLine);
        Assert.Equal("A & B", song.DisplayArtist);
        Assert.Equal(CatalogIds.Album(null, "A & B", "Al"), song.Album.Id);
        Assert.Single(catalog.SearchSongs("A & B"));
    }
}
