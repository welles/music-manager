package dev.welles.musicmanager.feature.player

import android.content.Context
import android.util.Log
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.PlayEvent
import java.io.File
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
 * Sends starts and plays to the server. What cannot be sent (no network in a tunnel, server down) is kept on disk and
 * sent later with its original time, so the statistics stay complete.
 */
class PlayReporter(context: Context, private val api: MusicManagerApi, private val scope: CoroutineScope) {
    private val file = File(context.filesDir, "pending-plays.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var pending: MutableList<PendingPlay>? = null
    private var retry: Job? = null

    fun report(songId: String, event: PlayEvent, at: Long) {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                val list = load()
                list += PendingPlay(songId, event.value, at)
                while (list.size > MAX_PENDING) list.removeAt(0)
                save(list)
                flush(list)
            }
        }
    }

    /** Sends what is still pending, e.g. when the service starts. */
    fun flush() {
        scope.launch(Dispatchers.IO) { mutex.withLock { flush(load()) } }
    }

    private suspend fun flush(list: MutableList<PendingPlay>) {
        while (list.isNotEmpty()) {
            val next = list.first()
            try {
                api.play(next.songId, PlayEvent.entries.first { it.value == next.event }, next.at)
            } catch (e: ApiException) {
                val status = e.status
                // The server refuses this one for good (song gone): drop it. Anything else is tried again later.
                if (status == null || status !in 400..499 || status in RETRY_STATUS) {
                    scheduleRetry()
                    return
                }
                Log.w(TAG, "Dropping ${next.event} of ${next.songId}: ${e.message}")
            }
            list.removeAt(0)
            save(list)
        }
    }

    private fun scheduleRetry() {
        if (retry?.isActive == true) return
        retry = scope.launch {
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
        val RETRY_STATUS = setOf(401, 403, 408, 429)
    }
}
