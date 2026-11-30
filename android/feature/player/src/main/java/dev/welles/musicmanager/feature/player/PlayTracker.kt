package dev.welles.musicmanager.feature.player

import dev.welles.musicmanager.core.api.PlayEvent
import kotlin.math.min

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

/**
 * Follows the current song and reports to the statistics: [PlayEvent.Started] when it begins to play, and
 * [PlayEvent.Played] once [PlayRule] is met. A start without a play is what the server counts as a skip.
 *
 * Not thread-safe: called from the player's thread.
 */
class PlayTracker(private val clock: () -> Long, private val report: (songId: String, event: PlayEvent, at: Long) -> Unit) {
    private var songId: String? = null
    private var durationMs = 0L
    private var listenedMs = 0L
    private var playingSince: Long? = null
    private var started = false
    private var played = false

    val listened: Long get() = listenedMs

    /** Another song is current (or the same one again, on repeat). */
    fun onItem(songId: String?, durationMs: Long) {
        val now = clock()
        val wasPlaying = playingSince != null
        accumulate(now)
        check(now)
        this.songId = songId
        this.durationMs = durationMs
        listenedMs = 0
        playingSince = null
        started = false
        played = false
        if (wasPlaying) onPlaying(true)
    }

    fun onPlaying(playing: Boolean) {
        val now = clock()
        val id = songId ?: return
        if (playing) {
            if (playingSince != null) return
            playingSince = now
            if (!started) {
                started = true
                report(id, PlayEvent.Started, now)
            }
        } else {
            accumulate(now)
            playingSince = null
            check(now)
        }
    }

    /** Called regularly while playing, so a play is reported when it happens and not only at the song's end. */
    fun tick() {
        val now = clock()
        accumulate(now)
        check(now)
    }

    private fun accumulate(now: Long) {
        val since = playingSince ?: return
        listenedMs += (now - since).coerceAtLeast(0)
        playingSince = now
    }

    private fun check(now: Long) {
        val id = songId ?: return
        if (started && !played && listenedMs >= PlayRule.thresholdMs(durationMs)) {
            played = true
            report(id, PlayEvent.Played, now)
        }
    }
}
