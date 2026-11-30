package dev.welles.musicmanager.core.api

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class MusicManagerApiTest {
    private val server = MockWebServer()
    private lateinit var config: ServerConfig
    private lateinit var api: MusicManagerApi

    @Before
    fun setUp() {
        server.start()
        config = ServerConfig(server.url("/").toString(), "secret", "client-id", "client-secret")
        val client = AuthInterceptor.configure(OkHttpClient.Builder(), { config }, "Test").build()
        api = MusicManagerApi(client) { config }
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun sendsKeysAndReadsInfo() = runTest {
        server.enqueue(MockResponse(body = """{"apiVersion":1,"serverVersion":"1.0.0","app":{"versionCode":7,"versionName":"abc1234","size":10},"extra":1}"""))
        val info = api.info()
        assertEquals(1, info.apiVersion)
        assertEquals(7, info.app?.versionCode)

        val request = server.takeRequest()
        assertEquals("/api/v1/info", request.url.encodedPath)
        assertEquals("Bearer secret", request.headers["Authorization"])
        assertEquals("client-id", request.headers["CF-Access-Client-Id"])
        assertEquals("client-secret", request.headers["CF-Access-Client-Secret"])
        assertEquals("Test", request.headers["X-Client-Name"])
    }

    @Test
    fun defaultsAreSentButNullsAreNot() = runTest {
        server.enqueue(MockResponse(body = """{"id":3,"name":"Deemix","folderName":"deemix","enabled":true}"""))
        api.saveSource(SourceProfile(name = "Deemix", folderName = "deemix"))
        val body = server.takeRequest().body!!.utf8()
        // A new source is enabled: the server must see it, it reads a missing value as false.
        assertTrue(body, body.contains("\"enabled\":true"))
        assertFalse(body, body.contains("\"id\""))
    }

    @Test
    fun readsSongsWithReplayGain() = runTest {
        server.enqueue(
            MockResponse(
                body = """{"id":"al-1","name":"Album","artist":"A","songs":[
                    {"id":"tr-1","title":"One","artist":"A","albumId":"al-1","album":"Album","albumArtist":"A","suffix":"m4a","duration":200,
                     "replayGain":{"trackGain":-7.5,"trackPeak":0.98}},
                    {"id":"tr-2","title":"Two","artist":"A","albumId":"al-1","album":"Album","albumArtist":"A","suffix":"m4a"}]}""",
            ),
        )
        val songs = api.album("al-1").songs!!
        assertEquals(-7.5, songs[0].replayGain!!.trackGain!!, 0.0)
        assertNull(songs[1].replayGain)
    }

    @Test
    fun turnsErrorsIntoMessages() = runTest {
        server.enqueue(MockResponse(code = 401, body = """{"error":"Invalid API key"}"""))
        val error = assertThrows(ApiException::class.java) { kotlinx.coroutines.runBlocking { api.info() } }
        assertEquals(401, error.status)
        assertEquals("Invalid API key", error.message)
    }

    @Test
    fun sendsPlaysAndReports() = runTest {
        server.enqueue(MockResponse(code = 204))
        api.play("tr-1", PlayEvent.Played, 1234)
        assertEquals("""{"songId":"tr-1","event":"played","at":1234}""", server.takeRequest().body?.utf8())

        server.enqueue(MockResponse(body = """{"id":3,"songId":"tr-1","count":1,"note":"Knackser"}"""))
        assertEquals(3, api.report("tr-1", "Knackser").id)
        val request = server.takeRequest()
        assertEquals("/api/v1/songs/tr-1/report", request.url.encodedPath)
        assertEquals("""{"note":"Knackser"}""", request.body?.utf8())
    }

    @Test
    fun followsNoRedirectWithTheKeys() = runTest {
        // Cloudflare Access sends a missing or wrong service token to its login page.
        server.enqueue(MockResponse(code = 302, headers = okhttp3.Headers.headersOf("Location", "https://example.cloudflareaccess.com/login")))
        val error = assertThrows(ApiException::class.java) { kotlinx.coroutines.runBlocking { api.info() } }
        assertEquals(302, error.status)
        assertEquals(1, server.requestCount)
    }
}
