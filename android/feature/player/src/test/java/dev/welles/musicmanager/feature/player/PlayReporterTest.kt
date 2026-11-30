package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.PlayEvent
import dev.welles.musicmanager.core.api.ServerConfig
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlayReporterTest {
    private val server = MockWebServer()
    private lateinit var api: MusicManagerApi
    private lateinit var file: File

    @Before
    fun setUp() {
        server.start()
        val config = ServerConfig(server.url("/").toString(), "key", "", "")
        api = MusicManagerApi(OkHttpClient()) { config }
        file = File(Files.createTempDirectory("reporter").toFile(), "pending.json")
    }

    @After
    fun tearDown() = server.close()

    /** Its own flushes and retries never run (their scheduler is not advanced): the test sends itself. */
    private fun reporter() = PlayReporter(file, api, CoroutineScope(Job()), StandardTestDispatcher(TestCoroutineScheduler()))

    @Test
    fun reportsAreOnDiskBeforeTheyAreSent() = runTest {
        // A report is saved at once; a reporter of a later run still sends it.
        reporter().report("tr-1", PlayEvent.Played, 1234)
        assertTrue(file.readText().contains("tr-1"))

        server.enqueue(MockResponse(code = 204))
        val later = reporter()
        later.send()
        assertEquals(0, later.pendingCount)
        assertTrue(server.takeRequest().body!!.utf8().contains("\"at\":1234"))
    }

    @Test
    fun aFailureIsKeptAndSentLaterInOrder() = runTest {
        val reporter = reporter()
        server.enqueue(MockResponse(code = 503))
        reporter.report("tr-1", PlayEvent.Started, 1)
        reporter.report("tr-1", PlayEvent.Played, 2)
        reporter.send()
        assertEquals(2, reporter.pendingCount)

        server.enqueue(MockResponse(code = 204))
        server.enqueue(MockResponse(code = 204))
        reporter.send()
        assertEquals(0, reporter.pendingCount)
        server.takeRequest() // the failed one
        assertTrue(server.takeRequest().body!!.utf8().contains("started"))
        assertTrue(server.takeRequest().body!!.utf8().contains("played"))
    }

    @Test
    fun aSongThatIsGoneIsDropped() = runTest {
        val reporter = reporter()
        server.enqueue(MockResponse(code = 404))
        server.enqueue(MockResponse(code = 204))
        reporter.report("tr-gone", PlayEvent.Played, 1)
        reporter.report("tr-1", PlayEvent.Played, 2)
        reporter.send()
        assertEquals(0, reporter.pendingCount)
    }
}
