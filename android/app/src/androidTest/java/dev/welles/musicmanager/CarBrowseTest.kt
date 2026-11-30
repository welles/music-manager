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

        // An album with at least two songs (and the two play rows).
        val entries = albums.asSequence().map { children(it.mediaId) }.first { it.size >= 4 }
        // "Alle abspielen" and "Zufällig abspielen" first, then the songs.
        assertEquals(listOf("playall", "shuffleall"), entries.take(2).map { it.mediaId.substringBefore(':') })
        val songs = entries.drop(2)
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
            val songs = children(children("albums").first().mediaId).drop(2)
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

    /**
     * The buttons of an entry, through the legacy browser as Android Auto uses them: the session offers them in the root,
     * each entry names its own, and the car sends them with the entry's ID. Also the links of "now playing".
     */
    @Test
    fun theButtonsOfAnEntryPlayAndQueueAsTheCarSendsThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val album = children("albums").first().mediaId
        val songs = children(album).drop(2)
        val connected = java.util.concurrent.CountDownLatch(1)
        val hints = android.os.Bundle().apply { putInt(androidx.media.utils.MediaConstants.BROWSER_ROOT_HINTS_KEY_CUSTOM_BROWSER_ACTION_LIMIT, 4) }
        val compat = main {
            android.support.v4.media.MediaBrowserCompat(
                context, ComponentName(context, PlaybackService::class.java),
                object : android.support.v4.media.MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() = connected.countDown()
                },
                hints,
            ).also { it.connect() }
        }
        try {
            assertTrue("legacy browser not connected", connected.await(20, TimeUnit.SECONDS))
            val actions = main { compat.extras }!!
                .getParcelableArrayList(androidx.media.utils.MediaConstants.BROWSER_SERVICE_EXTRAS_KEY_CUSTOM_BROWSER_ACTION_ROOT_LIST, android.os.Bundle::class.java)!!
            assertEquals(4, actions.size)
            assertTrue(actions.all { it.getString(androidx.media.utils.MediaConstants.EXTRAS_KEY_CUSTOM_BROWSER_ACTION_ICON_URI)?.startsWith("android.resource://") == true })

            // A song of the album has three buttons, the album four.
            val loaded = java.util.concurrent.CountDownLatch(1)
            var items: List<android.support.v4.media.MediaBrowserCompat.MediaItem> = emptyList()
            main {
                compat.subscribe(album, object : android.support.v4.media.MediaBrowserCompat.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<android.support.v4.media.MediaBrowserCompat.MediaItem>) {
                        items = children
                        loaded.countDown()
                    }
                })
            }
            assertTrue(loaded.await(20, TimeUnit.SECONDS))
            val ids = items[2].description.extras?.getStringArrayList(androidx.media.utils.MediaConstants.DESCRIPTION_EXTRAS_KEY_CUSTOM_BROWSER_ACTION_ID_LIST)
            assertEquals(3, ids?.size)

            fun send(action: String, mediaId: String): android.os.Bundle? {
                val done = java.util.concurrent.CountDownLatch(1)
                var result: android.os.Bundle? = null
                val extras = android.os.Bundle().apply { putString(androidx.media.utils.MediaConstants.EXTRAS_KEY_CUSTOM_BROWSER_ACTION_MEDIA_ITEM_ID, mediaId) }
                main {
                    compat.sendCustomAction(action, extras, object : android.support.v4.media.MediaBrowserCompat.CustomActionCallback() {
                        override fun onResult(action: String, extras: android.os.Bundle, resultData: android.os.Bundle?) {
                            result = resultData ?: android.os.Bundle()
                            done.countDown()
                        }

                        override fun onError(action: String, extras: android.os.Bundle, data: android.os.Bundle?) = done.countDown()
                    })
                }
                assertTrue("no answer to $action", done.await(20, TimeUnit.SECONDS))
                return result
            }

            // Play the album: the car then opens "now playing".
            val played = send("dev.welles.musicmanager.action.PLAY", album)
            assertEquals(true, played?.getBoolean(androidx.media.utils.MediaConstants.EXTRAS_KEY_CUSTOM_BROWSER_ACTION_RESULT_SHOW_PLAYING_ITEM))
            Thread.sleep(2000)
            main { assertEquals(songs.size, browser.mediaItemCount) }

            // A song as the next one: right after the current one, with a message for the car.
            val next = send("dev.welles.musicmanager.action.PLAY_NEXT", songs.last().mediaId)
            assertTrue(next?.getString(androidx.media.utils.MediaConstants.EXTRAS_KEY_CUSTOM_BROWSER_ACTION_RESULT_MESSAGE)?.startsWith("Als Nächstes") == true)
            Thread.sleep(1000)
            main {
                assertEquals(songs.size + 1, browser.mediaItemCount)
                assertEquals(songs.last().mediaId.substringAfter('|'), browser.getMediaItemAt(browser.currentMediaItemIndex + 1).mediaId)
            }

            // "Now playing" links artist and album to their pages.
            val metadata = android.support.v4.media.session.MediaControllerCompat(context, compat.sessionToken).metadata
            assertTrue(metadata.getString("androidx.car.app.mediaextensions.KEY_SUBTITLE_LINK_MEDIA_ID")?.startsWith("artist:") == true)
            assertEquals(album, metadata.getString("androidx.car.app.mediaextensions.KEY_DESCRIPTION_LINK_MEDIA_ID"))

            // The connection display is the last button beside the player; the local server answers fast.
            val display = android.support.v4.media.session.MediaControllerCompat(context, compat.sessionToken).playbackState.customActions.last()
            assertTrue("display: ${display.name}", display.name.startsWith("Verbindung gut"))

            // "Zufällig abspielen" plays the whole album, starting at the first song of the random order.
            send("dev.welles.musicmanager.action.SHUFFLE", album)
            Thread.sleep(2000)
            main {
                assertTrue(browser.shuffleModeEnabled)
                assertEquals(browser.currentTimeline.getFirstWindowIndex(true), browser.currentMediaItemIndex)
            }
            // A tap on a song afterwards plays in order again.
            main { browser.setMediaItem(songs[0]) }
            Thread.sleep(2000)
            main { assertTrue(!browser.shuffleModeEnabled) }

            // The app's shuffle (an unset start index) also starts at the first song of the random order.
            main {
                browser.shuffleModeEnabled = true
                browser.setMediaItems(songs.map { MediaItem.Builder().setMediaId(it.mediaId.substringAfter('|')).build() }, true)
            }
            Thread.sleep(2000)
            main {
                assertEquals(songs.size, browser.mediaItemCount)
                assertEquals(browser.currentTimeline.getFirstWindowIndex(true), browser.currentMediaItemIndex)
                browser.shuffleModeEnabled = false
            }

            // A failed button tells the car why.
            val failed = send("dev.welles.musicmanager.action.QUEUE", "album:does-not-exist")
            assertTrue("failure message", failed?.getString(androidx.media.utils.MediaConstants.EXTRAS_KEY_CUSTOM_BROWSER_ACTION_RESULT_MESSAGE) != null)
            main { browser.stop() }
        } finally {
            main { compat.disconnect() }
        }
    }
}
