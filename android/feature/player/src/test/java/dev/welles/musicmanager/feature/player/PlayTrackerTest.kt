package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.PlayEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayTrackerTest {
    private var now = 0L
    private val events = mutableListOf<Pair<String, PlayEvent>>()
    private val tracker = PlayTracker({ now }, { now }) { id, event, _ -> events += id to event }

    private fun play(ms: Long) {
        tracker.onPlaying(true)
        now += ms
        tracker.tick()
    }

    private fun started(id: String) = id to PlayEvent.Started
    private fun played(id: String) = id to PlayEvent.Played

    @Test
    fun rule() {
        assertEquals(90_000, PlayRule.thresholdMs(180_000))
        assertEquals(240_000, PlayRule.thresholdMs(600_000))
        assertEquals(18_000, PlayRule.thresholdMs(20_000))
        assertEquals(240_000, PlayRule.thresholdMs(0))
    }

    @Test
    fun skippingTheOutroStillCountsAsPlayed() {
        tracker.onItem("tr-1", 200_000, playing = false)
        play(150_000)
        tracker.onItem("tr-2", 200_000, playing = true) // next pressed during the outro, the next one plays at once
        assertEquals(listOf(started("tr-1"), played("tr-1"), started("tr-2")), events)
    }

    @Test
    fun anEarlySkipIsOnlyAStart() {
        tracker.onItem("tr-1", 200_000, playing = false)
        play(20_000)
        tracker.onItem("tr-2", 200_000, playing = false)
        assertEquals(listOf(started("tr-1")), events)
    }

    @Test
    fun aSongThatNeverPlaysIsNotStarted() {
        // Next pressed twice while loading: the song in between never made a sound.
        tracker.onItem("tr-1", 200_000, playing = false)
        tracker.onItem("tr-2", 200_000, playing = false)
        play(1_000)
        assertEquals(listOf(started("tr-2")), events)
    }

    @Test
    fun seekingDoesNotCountAndPausesAreLeftOut() {
        tracker.onItem("tr-1", 200_000, playing = false)
        play(60_000)
        tracker.onPlaying(false)
        now += 600_000 // paused for ten minutes
        play(39_000)
        assertEquals(listOf(started("tr-1")), events)
        play(1_000)
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun pausingAfterTheThresholdReportsThePlay() {
        tracker.onItem("tr-1", 100_000, playing = false)
        tracker.onPlaying(true)
        now += 60_000
        tracker.onPlaying(false)
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun repeatCountsAgain() {
        tracker.onItem("tr-1", 60_000, playing = false)
        play(60_000)
        tracker.onItem("tr-1", 60_000, playing = true)
        play(30_000)
        assertEquals(listOf(started("tr-1"), played("tr-1"), started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun playingAgainAfterTheEndCountsAgain() {
        tracker.onItem("tr-1", 60_000, playing = false)
        play(60_000)
        tracker.onPlaying(false) // ended
        tracker.onRestart()
        play(30_000)
        assertEquals(listOf(started("tr-1"), played("tr-1"), started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun restartingBeforeThePlayKeepsCounting() {
        tracker.onItem("tr-1", 100_000, playing = false)
        play(30_000)
        tracker.onRestart() // back to the beginning before it counted: still the same listen
        play(20_000)
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun progressSurvivesARestartOfTheService() {
        tracker.onItem("tr-1", 100_000, playing = false)
        play(40_000)
        tracker.onPlaying(false)
        val saved = tracker.state

        val restarted = PlayTracker({ now }, { now }) { id, event, _ -> events += id to event }
        restarted.onItem("tr-1", 100_000, playing = false)
        restarted.restore(saved)
        restarted.onPlaying(true)
        now += 10_000
        restarted.tick()
        // No second start, and the 40 s before count towards the play.
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun aPlayedSongIsNotStartedAgainAfterARestart() {
        tracker.onItem("tr-1", 100_000, playing = false)
        play(60_000)
        val saved = tracker.state
        val restarted = PlayTracker({ now }, { now }) { id, event, _ -> events += id to event }
        restarted.onItem("tr-1", 100_000, playing = false)
        restarted.restore(saved)
        restarted.onPlaying(true)
        now += 40_000
        restarted.tick()
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun savedProgressOfAnotherSongIsIgnored() {
        tracker.onItem("tr-1", 100_000, playing = false)
        play(40_000)
        val saved = tracker.state
        val restarted = PlayTracker({ now }, { now }) { id, event, _ -> events += id to event }
        restarted.onItem("tr-2", 100_000, playing = false)
        restarted.restore(saved)
        restarted.onPlaying(true)
        assertEquals(listOf(started("tr-1"), started("tr-2")), events)
    }

    @Test
    fun markingByHandCountsOnceAndNotAgainAtTheThreshold() {
        tracker.onItem("tr-1", 200_000, playing = false)
        play(10_000)
        tracker.markPlayed()
        tracker.markPlayed()
        play(150_000)
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }

    @Test
    fun markingASongNotYetPlayingStartsIt() {
        tracker.onItem("tr-1", 200_000, playing = false)
        tracker.markPlayed()
        tracker.onPlaying(true)
        assertEquals(listOf(started("tr-1"), played("tr-1")), events)
    }
}
