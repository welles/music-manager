package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.PlayEvent
import kotlin.math.min
import kotlinx.serialization.Serializable

/**
 * When a song counts as played, like Last.fm: once it was actually listened to for half its length or four minutes,
 * whichever comes first. Very short songs (under 30 s) must run almost to the end. Only time spent playing counts, not
 * seeking, so skipping an outro after that point does not matter.
 */
object PlayRule {
    const val MAX_MS = 4 * 60_000L
    const val SHORT_MS = 30_000L

    fun thresholdMs(durationMs: Long): Long = when {
        durationMs <= 0 -> MAX_MS
        durationMs < SHORT_MS -> durationMs * 9 / 10
        else -> min(durationMs / 2, MAX_MS)
    }
}

/** What the tracker knows about the current song; saved with the queue, so a restart of the service keeps it. */
@Serializable
data class TrackerState(val songId: String, val durationMs: Long, val listenedMs: Long, val started: Boolean, val played: Boolean)

/**
 * Follows the current song and reports to the statistics: [PlayEvent.Started] when it actually begins to play, and
 * [PlayEvent.Played] once [PlayRule] is met. A start without a play is what the server counts as a skip.
 *
 * [elapsed] measures listening time (monotonic, e.g. elapsedRealtime); [wallClock] only dates the reports.
 * Not thread-safe: called from the player's thread.
 */
class PlayTracker(
    private val elapsed: () -> Long,
    private val wallClock: () -> Long,
    private val report: (songId: String, event: PlayEvent, at: Long) -> Unit,
) {
    private var songId: String? = null
    private var durationMs = 0L
    private var listenedMs = 0L
    private var playingSince: Long? = null
    private var started = false
    private var played = false

    val state: TrackerState? get() {
        val id = songId ?: return null
        accumulate(elapsed())
        return TrackerState(id, durationMs, listenedMs, started, played)
    }

    /** Takes over what was saved, if it is about the song that is current again. */
    fun restore(saved: TrackerState?) {
        if (saved == null || saved.songId != songId || started || listenedMs > 0) return
        listenedMs = saved.listenedMs
        started = saved.started
        played = saved.played
    }

    /**
     * Another song is current (or the same one again, on repeat). [playing] is whether the player plays right now:
     * true for a seamless change to the next song; a song that is still loading is started once it plays.
     */
    fun onItem(songId: String?, durationMs: Long, playing: Boolean) {
        val now = elapsed()
        accumulate(now)
        check()
        this.songId = songId
        this.durationMs = durationMs
        listenedMs = 0
        playingSince = null
        started = false
        played = false
        if (playing) onPlaying(true)
    }

    /** The current song was started over (after its end, or "previous" at its beginning): once counted, it counts anew. */
    fun onRestart() {
        if (!played) return
        val playing = playingSince != null
        onItem(songId, durationMs, playing)
    }

    /**
     * Counts the current song as played right away, by hand (a tap on the mark in the car); it was started then, too.
     * Nothing for a song already counted.
     */
    fun markPlayed() {
        val id = songId ?: return
        if (played) return
        accumulate(elapsed())
        if (!started) {
            started = true
            report(id, PlayEvent.Started, wallClock())
        }
        played = true
        report(id, PlayEvent.Played, wallClock())
    }

    fun onPlaying(playing: Boolean) {
        val now = elapsed()
        val id = songId ?: return
        if (playing) {
            if (playingSince != null) return
            playingSince = now
            if (!started) {
                started = true
                report(id, PlayEvent.Started, wallClock())
            }
        } else {
            accumulate(now)
            playingSince = null
            check()
        }
    }

    /** Called regularly while playing, so a play is reported when it happens and not only at the song's end. */
    fun tick() {
        accumulate(elapsed())
        check()
    }

    private fun accumulate(now: Long) {
        val since = playingSince ?: return
        listenedMs += (now - since).coerceAtLeast(0)
        playingSince = now
    }

    private fun check() {
        val id = songId ?: return
        if (started && !played && listenedMs >= PlayRule.thresholdMs(durationMs)) {
            played = true
            report(id, PlayEvent.Played, wallClock())
        }
    }
}
