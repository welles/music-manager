package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.PlayEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayTrackerTest {
    private var now = 0L
    private val events = mutableListOf<Pair<String, PlayEvent>>()
    private val tracker = PlayTracker({ now }) { id, event, _ -> events += id to event }

    private fun play(ms: Long) {
        tracker.onPlaying(true)
        now += ms
        tracker.tick()
    }

    @Test
    fun rule() {
        assertEquals(90_000, PlayRule.thresholdMs(180_000))
        assertEquals(240_000, PlayRule.thresholdMs(600_000))
        assertEquals(18_000, PlayRule.thresholdMs(20_000))
        assertEquals(240_000, PlayRule.thresholdMs(0))
    }

    @Test
    fun skippingTheOutroStillCountsAsPlayed() {
        tracker.onItem("tr-1", 200_000)
        play(150_000)
        tracker.onItem("tr-2", 200_000) // next pressed during the outro
        assertEquals(listOf("tr-1" to PlayEvent.Started, "tr-1" to PlayEvent.Played, "tr-2" to PlayEvent.Started), events)
    }

    @Test
    fun anEarlySkipIsOnlyAStart() {
        tracker.onItem("tr-1", 200_000)
        play(20_000)
        tracker.onItem("tr-2", 200_000)
        assertEquals(listOf("tr-1" to PlayEvent.Started, "tr-2" to PlayEvent.Started), events)
    }

    @Test
    fun seekingDoesNotCountAndPausesAreLeftOut() {
        tracker.onItem("tr-1", 200_000)
        play(60_000)
        tracker.onPlaying(false)
        now += 600_000 // paused for ten minutes
        play(39_000)
        assertEquals(listOf("tr-1" to PlayEvent.Started), events)
        play(1_000)
        assertEquals(listOf("tr-1" to PlayEvent.Started, "tr-1" to PlayEvent.Played), events)
    }

    @Test
    fun aSongThatIsOnlyQueuedIsNotStarted() {
        tracker.onItem("tr-1", 200_000)
        tracker.onItem("tr-2", 200_000)
        assertEquals(emptyList<Pair<String, PlayEvent>>(), events)
    }

    @Test
    fun repeatCountsAgain() {
        tracker.onItem("tr-1", 60_000)
        play(60_000)
        tracker.onItem("tr-1", 60_000)
        play(30_000)
        assertEquals(4, events.size)
        assertEquals(PlayEvent.Played, events.last().second)
    }
}
