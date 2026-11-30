package dev.welles.musicmanager.feature.player

import android.content.Context
import android.util.Log
import dev.welles.musicmanager.core.api.Song
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The queue as it was left: songs in their order, the current one and where in it. */
@Serializable
data class SavedQueue(
    val songs: List<Song>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean = false,
    val repeatMode: Int = 0,
    /** How far the current song was listened to, for the statistics. */
    val tracker: TrackerState? = null,
)

/**
 * Keeps the queue across restarts of the app (and for the system's "resume playback"). One per process ([get]), so a
 * service created right after the last one shares its write lock.
 */
class QueueStore private constructor(context: Context) {
    private val file = File(context.filesDir, "queue.json")
    private val json = Json { ignoreUnknownKeys = true }

    /** One write at a time, in order: two at once would share the temporary file. */
    private val writing = Mutex()

    suspend fun load(): SavedQueue? = withContext(Dispatchers.IO) {
        runCatching { if (file.exists()) json.decodeFromString<SavedQueue>(file.readText()) else null }
            .onFailure { Log.w("QueueStore", "Cannot read the saved queue", it) }
            .getOrNull()
            ?.takeIf { it.songs.isNotEmpty() }
    }

    companion object {
        @Volatile
        private var instance: QueueStore? = null

        fun get(context: Context): QueueStore =
            instance ?: synchronized(this) { instance ?: QueueStore(context.applicationContext).also { instance = it } }
    }

    /** Saves [queue]; null (an emptied queue) removes the saved one. */
    suspend fun save(queue: SavedQueue?) = withContext(Dispatchers.IO) {
        writing.withLock {
            runCatching {
                if (queue == null) {
                    file.delete()
                    return@runCatching
                }
                val temp = File(file.path + ".tmp")
                temp.writeText(json.encodeToString(queue))
                temp.renameTo(file)
            }.onFailure { Log.w("QueueStore", "Cannot save the queue", it) }
        }
    }
}
