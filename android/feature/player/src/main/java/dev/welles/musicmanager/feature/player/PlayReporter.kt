package dev.welles.musicmanager.feature.player

import android.util.Log
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.PlayEvent
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class PendingPlay(val songId: String, val event: String, val at: Long)

/**
 * Sends starts and plays to the server. Every report is written to disk first (right away, before anything is sent),
 * so it survives the process being killed; what cannot be sent (no network in a tunnel, server down) is sent later
 * with its original time, so the statistics stay complete.
 *
 * One per process (in the app's dependencies), as two would send the same file twice.
 */
class PlayReporter(
    private val file: File,
    private val api: MusicManagerApi,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Guards [pending] and the file; held only briefly, never while sending. */
    private val lock = Any()
    private var pending: MutableList<PendingPlay>? = null

    /** Lets one flush run at a time, so the same report is not sent twice. */
    private val sending = Mutex()
    private var retry: Job? = null

    fun report(songId: String, event: PlayEvent, at: Long) {
        synchronized(lock) {
            val list = load()
            list += PendingPlay(songId, event.value, at)
            while (list.size > MAX_PENDING) list.removeAt(0)
            save(list)
        }
        flush()
    }

    /** Sends what is pending (also what an earlier run left). */
    fun flush() {
        scope.launch(dispatcher) { send() }
    }

    /** Sends the pending reports in order; stops at the first that must be tried again later. */
    internal suspend fun send() = sending.withLock { sendPending() }

    private suspend fun sendPending() {
        while (true) {
            val next = synchronized(lock) { load().firstOrNull() } ?: return
            val event = PlayEvent.entries.firstOrNull { it.value == next.event }
            if (event != null) {
                try {
                    api.play(next.songId, event, next.at)
                } catch (e: ApiException) {
                    // Only "this song is gone" (404) or a refused report (400) is final: the rest is tried again.
                    if (e.status != 404 && e.status != 400) {
                        scheduleRetry()
                        return
                    }
                    Log.w(TAG, "Dropping ${next.event} of ${next.songId}: ${e.message}")
                }
            }
            synchronized(lock) {
                val list = load()
                if (list.firstOrNull() == next) {
                    list.removeAt(0)
                    save(list)
                }
            }
        }
    }

    internal val pendingCount: Int get() = synchronized(lock) { load().size }

    private fun scheduleRetry() {
        if (retry?.isActive == true) return
        retry = scope.launch(dispatcher) {
            delay(RETRY_MS)
            flush()
        }
    }

    private fun load(): MutableList<PendingPlay> = pending ?: runCatching {
        if (file.exists()) json.decodeFromString<List<PendingPlay>>(file.readText()).toMutableList() else mutableListOf()
    }.getOrElse { mutableListOf() }.also { pending = it }

    private fun save(list: List<PendingPlay>) {
        runCatching {
            val temp = File(file.path + ".tmp")
            temp.writeText(json.encodeToString(list))
            temp.renameTo(file)
        }.onFailure { Log.w(TAG, "Cannot save pending plays", it) }
    }

    private companion object {
        const val TAG = "PlayReporter"
        const val MAX_PENDING = 2000
        const val RETRY_MS = 60_000L
    }
}
