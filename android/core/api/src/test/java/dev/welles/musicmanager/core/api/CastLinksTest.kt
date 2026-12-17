package dev.welles.musicmanager.core.api

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class CastLinksTest {
    /** The same value as the server's CastTests.SignatureIsStable: both sides sign alike. */
    @Test
    fun signsLikeTheServer() {
        assertEquals("cMFvsvV6hR_TYqpqdcP2BNVCeUauqd9NcVeuoVZhMAo", CastLinks.sign("test-app-key", CastLinks.SONG, "tr-1", 1_800_000_000))
    }

    @Test
    fun buildsUrlsUnderTheCastAddress() {
        val base = "http://192.168.1.10:8080".toHttpUrl()
        val stream = CastLinks.streamUrl(base, "test-app-key", "tr-1", 1_800_000_000)
        assertEquals("http://192.168.1.10:8080/cast/songs/tr-1/stream?exp=1800000000&sig=cMFvsvV6hR_TYqpqdcP2BNVCeUauqd9NcVeuoVZhMAo", stream.toString())
        val cover = CastLinks.coverUrl("https://music.example.com/sub".toHttpUrl(), "k", "al-2", 600, 5)
        assertEquals("/sub/cast/covers/al-2", cover.encodedPath)
        assertEquals("600", cover.queryParameter("size"))
        assertEquals(CastLinks.sign("k", CastLinks.COVER, "al-2", 5), cover.queryParameter("sig"))
    }
}
