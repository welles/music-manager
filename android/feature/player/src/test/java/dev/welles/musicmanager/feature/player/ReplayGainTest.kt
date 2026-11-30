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
}
