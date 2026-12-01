package dev.welles.musicmanager.feature.player

import kotlin.math.log10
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

    /** What happens to a song's volume, for the player's display. */
    fun status(trackGain: Double?, trackPeak: Double?, settings: PlayerSettings): ReplayGainStatus {
        if (settings.replayGain == ReplayGainMode.Off) return ReplayGainStatus.Off
        val volume = volume(trackGain, trackPeak, settings)
        val applied = if (volume > 0f) 20 * log10(volume.toDouble()) else Double.NEGATIVE_INFINITY
        val wanted = (trackGain ?: settings.untaggedDb.toDouble()) + settings.preampDb
        val preamp = settings.preampDb.toDouble()
        return if (trackGain == null) ReplayGainStatus.Untagged(settings.untaggedDb.toDouble(), preamp, applied)
        else ReplayGainStatus.Tagged(trackGain, trackPeak, preamp, applied, limited = applied < wanted - 0.05)
    }
}

/** The ReplayGain of the playing song as the player applies it; dB values are the volume change. */
sealed interface ReplayGainStatus {
    data object Off : ReplayGainStatus

    /** No tag: the setting's gain for untagged songs ([untaggedDb]) is used, plus the preamp. */
    data class Untagged(val untaggedDb: Double, val preampDb: Double, val appliedDb: Double) : ReplayGainStatus

    /** [limited]: less than tag and preamp ask, because the player cannot amplify or the peak would clip. */
    data class Tagged(val gainDb: Double, val peak: Double?, val preampDb: Double, val appliedDb: Double, val limited: Boolean) : ReplayGainStatus
}
