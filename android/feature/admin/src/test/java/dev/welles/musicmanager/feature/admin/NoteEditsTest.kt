package dev.welles.musicmanager.feature.admin

import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ReportItem
import dev.welles.musicmanager.core.api.ServerConfig
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NoteEditsTest {
    private val server = MockWebServer()
    private lateinit var api: MusicManagerApi
    private val errors = mutableListOf<String>()

    private fun report(note: String?) = ReportItem(id = 7, songId = "tr-1", note = note, reportedAt = "2026-11-30T10:00:00Z", lastReportedAt = "2026-11-30T10:00:00Z")

    @Before
    fun setUp() {
        server.start()
        val config = ServerConfig(server.url("/").toString(), "key", "", "")
        api = MusicManagerApi(OkHttpClient()) { config }
    }

    @After
    fun tearDown() = server.close()

    /** Lets the debounce run, the real HTTP call finish on its IO thread and its continuation run. */
    private fun TestScope.settle() = repeat(25) {
        advanceUntilIdle()
        Thread.sleep(20)
    }

    private fun TestScope.edits() = NoteEdits(api, this, { errors += it }, StandardTestDispatcher(testScheduler), delayMs = 800)

    @Test
    fun aNoteIsSavedAfterTypingStopsAndStaysShown() = runTest {
        val notes = edits()
        server.enqueue(MockResponse(code = 204))
        val old = report("alt")
        notes.edit(old, "neu")
        assertEquals("neu", notes.text(old))
        settle()
        assertEquals(1, server.requestCount)
        assertTrue(server.takeRequest().body!!.utf8().contains("\"note\":\"neu\""))
        // Saved; the list still has the old note: the card keeps showing the new one.
        assertEquals("neu", notes.text(old))
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun aNoteAddedOnTheServerMeanwhileWins() = runTest {
        val notes = edits()
        server.enqueue(MockResponse(code = 204))
        notes.edit(report("alt"), "neu")
        settle()
        // Reported again with a note from the player: the server note changed, it shows.
        assertEquals("neu\nKnackser", notes.text(report("neu\nKnackser")))
    }

    @Test
    fun onlyTheLastTextIsSaved() = runTest {
        val notes = edits()
        server.enqueue(MockResponse(code = 204))
        notes.edit(report(null), "a")
        notes.edit(report(null), "ab")
        settle()
        assertEquals(1, server.requestCount)
        assertTrue(server.takeRequest().body!!.utf8().contains("\"note\":\"ab\""))
    }

    @Test
    fun aFailedSaveKeepsTheEditAndSaysSo() = runTest {
        val notes = edits()
        server.enqueue(MockResponse(code = 503))
        notes.edit(report(null), "x")
        assertFalse(notes.save(report(null)))
        assertEquals("x", notes.text(report(null)))
        assertEquals(1, errors.size)
        settle()
        assertEquals("the timer was cancelled by the save", 1, server.requestCount)
    }

    @Test
    fun aDeletedReportForgetsItsEdit() = runTest {
        val notes = edits()
        notes.edit(report(null), "x")
        notes.drop(7)
        settle()
        assertEquals(0, server.requestCount)
        assertEquals("", notes.text(report(null)))
    }
}
