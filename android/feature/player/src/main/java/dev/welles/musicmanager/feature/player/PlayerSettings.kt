package dev.welles.musicmanager.feature.player

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Whether songs are levelled by their ReplayGain. */
enum class ReplayGainMode(val label: String) {
    Off("Aus"),
    Track("Pro Titel"),
}

/** What the server streams on a metered network (mobile data); on Wi-Fi the original file is played. */
enum class StreamQuality(val label: String, val format: String?, val kbps: Int?) {
    Original("Original", null, null),
    Opus192("Opus 192 kbit/s", "opus", 192),
    Opus128("Opus 128 kbit/s", "opus", 128),
    Opus96("Opus 96 kbit/s", "opus", 96),
}

data class PlayerSettings(
    val replayGain: ReplayGainMode = ReplayGainMode.Track,
    /** Added to every gain, in dB. */
    val preampDb: Float = 0f,
    /** Gain of songs without ReplayGain tags, in dB: about what tagged songs get, so they do not stand out. */
    val untaggedDb: Float = -6f,
    val mobileQuality: StreamQuality = StreamQuality.Opus128,
    /** How many of the next songs in the queue are loaded ahead (one after another), so they play without the server. */
    val preloadCount: Int = 5,
    /** Room for songs kept on the phone, in GB; beyond it the songs played longest ago go. */
    val offlineLimitGb: Float = 4f,
) {
    val offlineLimitBytes: Long get() = (offlineLimitGb * 1_000_000_000L).toLong()
}

private val Context.playerStore by preferencesDataStore("player")

class PlayerSettingsStore(private val context: Context) {
    private val replayGain = stringPreferencesKey("replayGain")
    private val preamp = floatPreferencesKey("preampDb")
    private val untagged = floatPreferencesKey("untaggedDb")
    private val mobileQuality = stringPreferencesKey("mobileQuality")
    private val preloadCount = intPreferencesKey("preloadCount")
    private val offlineLimit = floatPreferencesKey("offlineLimitGb")

    val settings: Flow<PlayerSettings> = context.playerStore.data.map { p ->
        val defaults = PlayerSettings()
        PlayerSettings(
            replayGain = p[replayGain]?.let { v -> ReplayGainMode.entries.find { it.name == v } } ?: defaults.replayGain,
            preampDb = p[preamp] ?: defaults.preampDb,
            untaggedDb = p[untagged] ?: defaults.untaggedDb,
            mobileQuality = p[mobileQuality]?.let { v -> StreamQuality.entries.find { it.name == v } } ?: defaults.mobileQuality,
            preloadCount = p[preloadCount] ?: defaults.preloadCount,
            offlineLimitGb = p[offlineLimit] ?: defaults.offlineLimitGb,
        )
    }

    suspend fun save(settings: PlayerSettings) {
        context.playerStore.edit {
            it[replayGain] = settings.replayGain.name
            it[preamp] = settings.preampDb
            it[untagged] = settings.untaggedDb
            it[mobileQuality] = settings.mobileQuality.name
            it[preloadCount] = settings.preloadCount
            it[offlineLimit] = settings.offlineLimitGb
        }
    }
}
