package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ServerConfig
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class LibraryTreeTest {
    private val server = MockWebServer()
    private lateinit var tree: LibraryTree

    private fun song(id: String, album: String = "al-1") =
        """{"id":"$id","title":"$id","artist":"A","albumId":"$album","album":"B","albumArtist":"A","suffix":"m4a"}"""

    private fun serve(routes: Map<String, String>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath.removePrefix("/api/v1/")
                val key = routes.keys.firstOrNull { path == it || "$path?${request.url.encodedQuery}".startsWith(it) }
                return key?.let { MockResponse(body = routes[it]!!) } ?: MockResponse(code = 404)
            }
        }
    }

    @Before
    fun setUp() {
        server.start()
        val config = ServerConfig(server.url("/").toString(), "key", "", "")
        tree = LibraryTree(MusicManagerApi(OkHttpClient()) { config }, "dev.welles.musicmanager")
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun aSongInAFolderKnowsItsFolder() {
        assertEquals("album:al-1" to "tr-2", LibraryTree.songInFolder("album:al-1|tr-2"))
        // A search query may contain anything; the song is after the last separator.
        assertEquals("search:a|b" to "tr-3", LibraryTree.songInFolder("search:a|b|tr-3"))
        assertNull(LibraryTree.songInFolder("album:al-1"))
        assertNull(LibraryTree.songInFolder("tr-1"))
        assertNull(LibraryTree.songInFolder("album:al-1|"))
        assertNull(LibraryTree.songInFolder("|tr-1"))
    }

    @Test
    fun anExactArtistNameBeatsMatchingSongs() = runTest {
        serve(
            mapOf(
                "search" to """{"artists":[{"id":"ar-1","name":"Gamma Solo"}],"albums":[],"songs":[${song("tr-9")}]}""",
                "artists/ar-1" to """{"id":"ar-1","name":"Gamma Solo","albums":[{"id":"al-3","name":"C","artist":"Gamma Solo","year":2025}]}""",
                "albums/al-3" to """{"id":"al-3","name":"C","artist":"Gamma Solo","songs":[${song("tr-1", "al-3")},${song("tr-2", "al-3")}]}""",
            ),
        )
        assertEquals(listOf("tr-1", "tr-2"), tree.playFromSearch("gamma solo").map { it.id })
    }

    @Test
    fun otherwiseTheMatchingSongsPlay() = runTest {
        serve(mapOf("search" to """{"artists":[{"id":"ar-1","name":"Gamma Solo"}],"albums":[],"songs":[${song("tr-9")}]}"""))
        assertEquals(listOf("tr-9"), tree.playFromSearch("lied").map { it.id })
    }

    @Test
    fun anUnlimitedPageOfAlbumsIsFetchedInParts() = runTest {
        val first = (1..500).joinToString(",") { """{"id":"al-$it","name":"N$it","artist":"A"}""" }
        val second = (501..520).joinToString(",") { """{"id":"al-$it","name":"N$it","artist":"A"}""" }
        serve(mapOf("albums?sort=alphabetical&offset=0" to "[$first]", "albums?sort=alphabetical&offset=500" to "[$second]"))
        assertEquals(520, tree.children(LibraryTree.ALBUMS, 0, Int.MAX_VALUE).size)
    }

    @Test
    fun theButtonsOfAnArtistPlayAllItsAlbumsNewestFirst() = runTest {
        serve(
            mapOf(
                "artists/ar-1" to """{"id":"ar-1","name":"G","albums":[{"id":"al-1","name":"Old","artist":"G","year":2001},""" +
                    """{"id":"al-2","name":"New","artist":"G","year":2020}]}""",
                "albums/al-1" to """{"id":"al-1","name":"Old","artist":"G","songs":[${song("tr-1")}]}""",
                "albums/al-2" to """{"id":"al-2","name":"New","artist":"G","songs":[${song("tr-2", "al-2")},${song("tr-3", "al-2")}]}""",
                "songs/tr-3" to song("tr-3", "al-2"),
            ),
        )
        assertEquals(listOf("tr-2", "tr-3", "tr-1"), tree.songsOf("artist:ar-1").map { it.id })
        assertEquals(listOf("tr-2", "tr-3"), tree.songsOf("album:al-2").map { it.id })
        // A song of a folder is only that song, not its folder.
        assertEquals(listOf("tr-3"), tree.songsOf("album:al-2|tr-3").map { it.id })
    }

    private val playlists = """[{"id":"pl-smart-favoriten","name":"Favoriten","kind":"smart"},""" +
        """{"id":"pl-3","name":"Roadtrip 2026","kind":"user"}]"""

    @Test
    fun theFavoritesPlayByTheirUsualNames() = runTest {
        serve(
            mapOf(
                "playlists/pl-smart-favoriten" to """{"id":"pl-smart-favoriten","name":"Favoriten","kind":"smart","songs":[${song("tr-5")},${song("tr-6")}]}""",
                "playlists" to playlists,
                "search" to """{"artists":[],"albums":[],"songs":[${song("tr-9")}]}""",
            ),
        )
        for (query in listOf("meine Favoriten", "Favoriten", "meine Lieblingslieder", "Favoriten-Playlist", "my favorites")) {
            assertEquals(query, listOf("tr-5", "tr-6"), tree.playFromSearch(query).map { it.id })
        }
    }

    @Test
    fun aPlaylistPlaysByItsName() = runTest {
        serve(
            mapOf(
                "playlists/pl-3" to """{"id":"pl-3","name":"Roadtrip 2026","kind":"user","songs":[${song("tr-7")}]}""",
                "playlists" to playlists,
                "search" to """{"artists":[],"albums":[],"songs":[${song("tr-9")}]}""",
            ),
        )
        assertEquals(listOf("tr-7"), tree.playFromSearch("die Playlist Roadtrip 2026").map { it.id })
        // Not a playlist's name: the search decides.
        assertEquals(listOf("tr-9"), tree.playFromSearch("Roadtrip").map { it.id })
    }

    @Test
    fun withoutPlaylistsTheSearchStillWorks() = runTest {
        serve(mapOf("search" to """{"artists":[],"albums":[],"songs":[${song("tr-9")}]}"""))
        assertEquals(listOf("tr-9"), tree.playFromSearch("meine Favoriten").map { it.id })
    }

    @Test
    fun aPlaylistOfTheUserNamedLikeTheFavoritesIsThatOne() = runTest {
        serve(
            mapOf(
                "playlists/pl-4" to """{"id":"pl-4","name":"Lieblingslieder","kind":"user","songs":[${song("tr-8")}]}""",
                "playlists" to """[{"id":"pl-smart-favoriten","name":"Favoriten","kind":"smart"},{"id":"pl-4","name":"Lieblingslieder","kind":"user"}]""",
                "search" to """{"artists":[],"albums":[],"songs":[${song("tr-9")}]}""",
            ),
        )
        assertEquals(listOf("tr-8"), tree.playFromSearch("meine Lieblingslieder").map { it.id })
    }

    @Test
    fun anArtistOfThatNameBeatsAPlaylistUnlessThePlaylistIsAskedFor() = runTest {
        serve(
            mapOf(
                "playlists/pl-5" to """{"id":"pl-5","name":"Gamma Solo","kind":"user","songs":[${song("tr-7")}]}""",
                "playlists" to """[{"id":"pl-5","name":"Gamma Solo","kind":"user"}]""",
                "search" to """{"artists":[{"id":"ar-1","name":"Gamma Solo"}],"albums":[],"songs":[]}""",
                "artists/ar-1" to """{"id":"ar-1","name":"Gamma Solo","albums":[{"id":"al-3","name":"C","artist":"Gamma Solo"}]}""",
                "albums/al-3" to """{"id":"al-3","name":"C","artist":"Gamma Solo","songs":[${song("tr-1", "al-3")}]}""",
            ),
        )
        assertEquals(listOf("tr-1"), tree.playFromSearch("Gamma Solo").map { it.id })
        assertEquals(listOf("tr-7"), tree.playFromSearch("die Playlist Gamma Solo").map { it.id })
    }

    @Test
    fun aPlaylistThatCannotBeLoadedLeavesItToTheSearch() = runTest {
        serve(
            mapOf(
                "playlists" to playlists,
                "search" to """{"artists":[],"albums":[],"songs":[${song("tr-9")}]}""",
            ),
        )
        // The list names the favorites, but loading them fails (404 here).
        assertEquals(listOf("tr-9"), tree.playFromSearch("meine Favoriten").map { it.id })
    }

    @Test
    fun anEmptyPlaylistOfThatNameLeavesItToTheFavorites() = runTest {
        serve(
            mapOf(
                "playlists/pl-4" to """{"id":"pl-4","name":"Lieblingslieder","kind":"user","songs":[]}""",
                "playlists/pl-smart-favoriten" to """{"id":"pl-smart-favoriten","name":"Favoriten","kind":"smart","songs":[${song("tr-5")}]}""",
                "playlists" to """[{"id":"pl-smart-favoriten","name":"Favoriten","kind":"smart"},{"id":"pl-4","name":"Lieblingslieder","kind":"user"}]""",
                "search" to """{"artists":[],"albums":[],"songs":[${song("tr-9")}]}""",
            ),
        )
        assertEquals(listOf("tr-5"), tree.playFromSearch("meine Lieblingslieder").map { it.id })
    }
}
