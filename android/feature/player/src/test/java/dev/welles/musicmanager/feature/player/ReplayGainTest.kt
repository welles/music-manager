package dev.welles.musicmanager.feature.player

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayGainTest {
    private val track = PlayerSettings(replayGain = ReplayGainMode.Track)

    @Test
    fun gainBecomesVolume() = assertEquals(0.5012f, ReplayGain.volume(-6.0, 0.9, track), 0.001f)

    @Test
    fun offIsFullVolume() = assertEquals(1f, ReplayGain.volume(-6.0, 0.9, track.copy(replayGain = ReplayGainMode.Off)))

    @Test
    fun positiveGainIsCapped() = assertEquals(1f, ReplayGain.volume(4.0, 0.5, track))

    @Test
    fun preampAndUntagged() {
        assertEquals(0.5012f, ReplayGain.volume(null, null, track.copy(untaggedDb = -6f)), 0.001f)
        assertEquals(0.2512f, ReplayGain.volume(-6.0, 0.9, track.copy(preampDb = -6f)), 0.001f)
    }

    @Test
    fun statusShowsWhatIsApplied() {
        assertEquals(ReplayGainStatus.Off, ReplayGain.status(-6.0, 0.9, track.copy(replayGain = ReplayGainMode.Off)))
        val tagged = ReplayGain.status(-6.0, 0.9, track) as ReplayGainStatus.Tagged
        assertEquals(-6.0, tagged.appliedDb, 0.01)
        assertEquals(false, tagged.limited)
        val untagged = ReplayGain.status(null, null, track.copy(untaggedDb = -6f)) as ReplayGainStatus.Untagged
        assertEquals(-6.0, untagged.appliedDb, 0.01)
    }

    @Test
    fun capsAreShownAsLimited() {
        val loud = ReplayGain.status(4.0, 0.5, track) as ReplayGainStatus.Tagged
        assertEquals(0.0, loud.appliedDb, 0.01)
        assertEquals(true, loud.limited)
        // -1 dB would let a peak of 1.3 clip: limited to 1/1.3 (about -2.28 dB).
        val peak = ReplayGain.status(-1.0, 1.3, track) as ReplayGainStatus.Tagged
        assertEquals(-2.28, peak.appliedDb, 0.01)
        assertEquals(true, peak.limited)
    }

    @Test
    fun preampIsNotALimit() {
        val tagged = ReplayGain.status(-6.0, null, track.copy(preampDb = -6f)) as ReplayGainStatus.Tagged
        assertEquals(-12.0, tagged.appliedDb, 0.01)
        assertEquals(false, tagged.limited)
        assertEquals(-6.0, tagged.preampDb, 0.0)
    }
}
