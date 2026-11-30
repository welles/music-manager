package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ServerConfig
import dev.welles.musicmanager.core.api.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SongActionsTest {
    private val server = MockWebServer()
    private lateinit var actions: SongActions
    private val song = Song(id = "tr-1", title = "One", artist = "A", albumId = "al-1", album = "B", albumArtist = "A", suffix = "m4a")

    @Before
    fun setUp() {
        server.start()
        val config = ServerConfig(server.url("/").toString(), "key", "", "")
        actions = SongActions(MusicManagerApi(OkHttpClient()) { config })
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun aFailedFavoriteGoesBack() = runTest {
        server.enqueue(MockResponse(code = 204))
        assertNull(actions.setFavorite(song, true))
        assertTrue(actions.isFavorite(song))

        server.enqueue(MockResponse(code = 503))
        assertNotNull(actions.setFavorite(song, false))
        assertTrue("the heart shows what the server has", actions.isFavorite(song))
        assertEquals("PUT", server.takeRequest().method)
    }

    @Test
    fun aReportCanBeTakenBack() = runTest {
        server.enqueue(MockResponse(body = """{"id":7,"songId":"tr-1","count":1,"note":"Knackser"}"""))
        server.enqueue(MockResponse(code = 204))
        val report = actions.report(song, "Knackser")!!.getOrThrow()
        assertEquals(7, report.id)
        assertNull(actions.withdraw(report))
        server.takeRequest()
        val undo = server.takeRequest()
        assertEquals("DELETE", undo.method)
        assertEquals("/api/v1/reports/7", undo.url.encodedPath)
        assertFalse("reporting never touches the favorite", actions.isFavorite(song))
    }

    @Test
    fun aSecondTapWhileReportingIsIgnored() = runTest {
        server.enqueue(
            MockResponse.Builder().body("""{"id":1,"songId":"tr-1","count":1}""").headersDelay(2, java.util.concurrent.TimeUnit.SECONDS).build(),
        )
        val first = async(kotlinx.coroutines.Dispatchers.IO) { actions.report(song) }
        // The first request has reached the server and waits for its answer.
        repeat(500) { if (server.requestCount == 0) Thread.sleep(10) }
        assertNull(actions.report(song))
        assertTrue(first.await()!!.isSuccess)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun undoTriesEveryReportEvenAfterAnError() = runTest {
        server.enqueue(MockResponse(code = 503))
        server.enqueue(MockResponse(code = 204))
        val reports = listOf(dev.welles.musicmanager.core.api.Report(1, "tr-1", 1), dev.welles.musicmanager.core.api.Report(1, "tr-1", 2))
        assertNotNull(actions.withdrawAll(reports))
        // Both withdrawals, then the question what is left.
        assertEquals(3, server.requestCount)
    }

    @Test
    fun theFlagFollowsReportsAndWhatTheServerKeeps() = runTest {
        assertFalse(actions.isReported(song))
        server.enqueue(MockResponse(body = """{"id":3,"songId":"tr-1","count":2}"""))
        val report = actions.report(song)!!.getOrThrow()
        assertTrue(actions.isReported(song))
        // Taken back, but reported elsewhere meanwhile: the server still has it open.
        server.enqueue(MockResponse(code = 204))
        server.enqueue(MockResponse(body = """{"id":"tr-1","title":"One","artist":"A","albumId":"al-1","album":"B","albumArtist":"A","suffix":"m4a","reported":true}"""))
        assertNull(actions.withdrawAll(listOf(report)))
        assertTrue(actions.isReported(song))
    }
}
