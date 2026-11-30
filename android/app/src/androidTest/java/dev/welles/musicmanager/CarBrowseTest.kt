package dev.welles.musicmanager

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.welles.musicmanager.feature.player.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Browses the playback service like Android Auto does. Needs the app set up against a server with music (debug: a local
 * server through `adb reverse`), so it is run by hand: `adb shell am instrument -w …`.
 */
@RunWith(AndroidJUnit4::class)
class CarBrowseTest {
    private lateinit var browser: MediaBrowser

    @Before
    fun connect() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        // Built on the main thread, waited for here: the main thread must stay free to connect.
        val future = main { MediaBrowser.Builder(context, token).setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync() }
        browser = future.get(20, TimeUnit.SECONDS)
    }

    @After
    fun release() = InstrumentationRegistry.getInstrumentation().runOnMainSync { if (::browser.isInitialized) browser.release() }

    private fun <T> main(block: () -> T): T {
        var result: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun children(id: String): List<MediaItem> =
        main { browser.getChildren(id, 0, 100, null) }.get(20, TimeUnit.SECONDS).value!!

    @Test
    fun browsesTabsAlbumsAndSongs() {
        val root = main { browser.getLibraryRoot(null) }.get(10, TimeUnit.SECONDS)
        assertEquals("root", root.value!!.mediaId)
        assertEquals(listOf("playlists", "recent", "albums", "artists"), children("root").map { it.mediaId })

        val albums = children("albums")
        assertTrue("albums: ${albums.map { it.mediaMetadata.title }}", albums.isNotEmpty())
        assertTrue(albums.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.artworkUri?.scheme == "content" })

        val songs = children(albums.first().mediaId)
        assertTrue(songs.isNotEmpty() && songs.all { it.mediaMetadata.isPlayable == true && it.mediaId.contains('|') })

        // Tapping the second song plays the album from there.
        main {
            browser.setMediaItem(songs[1])
            browser.prepare()
        }
        Thread.sleep(3000)
        main {
            assertEquals(songs.size, browser.mediaItemCount)
            assertEquals(1, browser.currentMediaItemIndex)
            browser.stop()
        }
        assertTrue(children("artists").isNotEmpty())
        assertTrue(children("playlists").isNotEmpty())
    }

    @Test
    fun searchesAndPlaysFromAVoiceRequest() {
        main { browser.search("Lied", null) }.get(20, TimeUnit.SECONDS)
        val found = main { browser.getSearchResult("Lied", 0, 100, null) }.get(20, TimeUnit.SECONDS).value!!
        assertTrue("search: ${found.size}", found.any { it.mediaMetadata.isPlayable == true })

        // "Hey Google, spiele Erstes Album": only the query comes.
        val request = MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("Erstes Album").build()).build()
        main {
            browser.setMediaItem(request)
            browser.prepare()
        }
        Thread.sleep(3000)
        main {
            assertEquals(3, browser.mediaItemCount)
            assertEquals("Erstes Album", browser.currentMediaItem?.mediaMetadata?.albumTitle?.toString())
            browser.stop()
        }
    }

    /**
     * On mobile data the server streams a transcode without a length; ExoPlayer then treats the song as live. Android
     * Auto reads the platform session: it must still get a position, or it shows no progress bar. Switches Wi-Fi off
     * for the test (metered network); needs a song whose transcode the server has not cached yet (a long one plays
     * best: the player buffers only about 50 s ahead).
     */
    @Test
    fun aStreamWithoutLengthStillHasAPositionForTheCar() {
        val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun run(command: String) = shell.executeShellCommand(command).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
        }
        run("svc wifi disable")
        try {
            Thread.sleep(2000)
            val songs = children(children("albums").first().mediaId)
            main {
                browser.setMediaItem(songs.first())
                browser.prepare()
                browser.play()
            }
            Thread.sleep(8000)
            val state = Regex("""state=PlaybackState \{state=PLAYING\(3\), position=(-?\d+)""").find(run("dumpsys media_session"))
            assertTrue("no playing session", state != null)
            assertTrue("the car gets no position: ${state!!.value}", state.groupValues[1].toLong() >= 0)
            main { browser.stop() }
        } finally {
            run("svc wifi enable")
        }
    }
}
