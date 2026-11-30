package dev.welles.musicmanager.feature.player

import kotlin.math.min
import kotlin.math.pow

/**
 * ReplayGain as the player's volume. Music Manager tags against -18 LUFS, so nearly every song gets a negative gain;
 * the player cannot amplify, so a positive gain (rare, very quiet recordings) is capped at full volume. The peak keeps
 * a gain from clipping.
 */
object ReplayGain {
    fun volume(trackGain: Double?, trackPeak: Double?, settings: PlayerSettings): Float {
        if (settings.replayGain == ReplayGainMode.Off) return 1f
        val db = (trackGain ?: settings.untaggedDb.toDouble()) + settings.preampDb
        var factor = 10.0.pow(db / 20)
        if (trackGain != null && trackPeak != null && trackPeak > 0) factor = min(factor, 1 / trackPeak)
        return factor.coerceIn(0.0, 1.0).toFloat()
    }
}
