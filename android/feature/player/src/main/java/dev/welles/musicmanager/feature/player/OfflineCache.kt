package dev.welles.musicmanager.feature.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dev.welles.musicmanager.core.api.Song
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A song that can be played without the server: what the app shows of it, and how much room it takes. */
@Serializable
data class CachedSong(
    val song: Song,
    /** The cache key of its audio: song ID and the quality it was loaded in. */
    val key: String,
    val bytes: Long,
    val cachedAt: Long,
    /** When it was last played (or cached, until then): the oldest go first when the cache is full. */
    val lastPlayed: Long,
)

/**
 * The songs kept on the phone: the audio in Media3's cache (filled while playing and by preloading), and an index of
 * the songs that are there completely. Only those count as offline; parts of skipped songs are cleaned up with the
 * rest. Each song keeps its cover too (one file per cover, shared by the songs of an album); covers count toward the
 * limit and go with the last song that uses them. When everything is larger than the limit, the songs not played for
 * the longest time are removed.
 */
@OptIn(UnstableApi::class)
class OfflineCache(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(context.filesDir, "offline")
    private val coversDir = File(dir, "covers")
    private val indexFile = File(dir, "index.json")
    private val json = Json { ignoreUnknownKeys = true }

    val cache: SimpleCache = SimpleCache(File(dir, "media"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))

    private val _songs = MutableStateFlow<Map<String, CachedSong>>(emptyMap())

    // Before the loading thread starts (see init), which sets it.
    private val _coverBytes = MutableStateFlow(0L)

    /** The IDs of the kept covers: [coverFile] answers without touching the disk (the app asks for every image). */
    private val kept: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Covers the server does not have (this run): not asked for again with every preload. */
    private val missing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The room the kept covers take (part of the limit). */
    val coverBytes: StateFlow<Long> = _coverBytes.asStateFlow()

    /** The index is read in the background (the app's start must not wait for it); changes wait for it. */
    private val loaded = CountDownLatch(1)

    init {
        thread(name = "OfflineCache.load") {
            // The covers first: listing them is quick, and the first images ask for them right away.
            refreshCovers()
            _songs.value = load()
            loaded.countDown()
        }
    }

    /** The kept cover of [coverId], if there is one: the car and the app show it without the server. */
    fun coverFile(coverId: String?): File? = coverId?.takeIf { it in kept }?.let { File(coversDir, "$it.jpg") }

    /**
     * Keeps the cover of [song], an offline song, if it is not kept yet. Loads it from the server (blocks, outside the
     * lock: the other changes need not wait for it); false when it cannot be had ([keepCovers] tries again later).
     */
    fun keepCover(song: Song): Boolean {
        val id = song.coverId ?: return true
        if (id in missing || coverFile(id) != null) return true
        val fetched = try {
            CoverProvider.fetch(appContext, id) ?: return false
        } catch (e: CoverMissing) {
            // The server has none: shown as the note, like online; not asked again until the next start.
            missing += id
            return true
        }
        synchronized(this) {
            // Removed meanwhile: not needed anymore.
            if (_songs.value.values.none { it.song.coverId == id }) return true
            runCatching {
                coversDir.mkdirs()
                val temp = File.createTempFile("cover", ".tmp", coversDir)
                try {
                    fetched.copyTo(temp, overwrite = true)
                    if (!temp.renameTo(File(coversDir, "$id.jpg"))) error("rename failed")
                } finally {
                    temp.delete()
                }
            }.onFailure { Log.w("OfflineCache", "Cannot keep the cover $id", it) }
            refreshCovers()
        }
        return true
    }

    /**
     * Keeps the covers of the offline songs that have none yet (songs kept before covers were, a failed load). Stops at
     * the first that cannot be loaded: without the server, every other one would wait for its timeout too.
     */
    suspend fun keepCovers() {
        loaded.await()
        for (song in _songs.value.values.map { it.song }.distinctBy { it.coverId }) {
            currentCoroutineContext().ensureActive()
            if (!keepCover(song)) return
        }
    }

    /** The songs there completely, by song ID. */
    val songs: StateFlow<Map<String, CachedSong>> = _songs.asStateFlow()


    /** The key of the song's complete copy, if there is one. */
    fun completeKey(songId: String): String? = _songs.value[songId]?.key?.takeIf(::isComplete)

    fun isComplete(key: String): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    /**
     * Records [song] as complete under [key] (after preloading or playing it through), then keeps the [limitBytes];
     * false when it is not complete after all.
     */
    @Synchronized
    fun completed(song: Song, key: String, limitBytes: Long, keep: Set<String>): Boolean {
        loaded.await()
        if (!isComplete(key)) return false
        val now = System.currentTimeMillis()
        val bytes = cache.getCachedBytes(key, 0, ContentMetadata.getContentLength(cache.getContentMetadata(key)))
        // Another quality of the same song is not needed anymore.
        keysOf(song.id).filter { it != key }.forEach(cache::removeResource)
        _songs.update { it + (song.id to CachedSong(song, key, bytes, now, it[song.id]?.lastPlayed ?: now)) }
        trim(limitBytes, keep + song.id)
        save()
        return true
    }

    /** [completed], and the song's cover with it. */
    fun completedWithCover(song: Song, key: String, limitBytes: Long, keep: Set<String>): Boolean =
        completed(song, key, limitBytes, keep).also { if (it) keepCover(song) }

    /** The song is being played: it goes to the back of the line for removal. */
    @Synchronized
    fun played(songId: String) {
        loaded.await()
        val entry = _songs.value[songId] ?: return
        _songs.update { it + (songId to entry.copy(lastPlayed = System.currentTimeMillis())) }
        save()
    }

    @Synchronized
    fun remove(songIds: Collection<String>) {
        loaded.await()
        songIds.forEach { id -> keysOf(id).forEach(cache::removeResource) }
        _songs.update { it - songIds.toSet() }
        save()
        dropUnusedCovers()
    }

    /**
     * Removes the songs played longest ago until the cache (parts of songs and covers included) fits into
     * [limitBytes]; [keep] (the playing song and the next ones) stay. A cover goes with the last song that uses it.
     */
    @Synchronized
    fun trim(limitBytes: Long, keep: Set<String>) {
        loaded.await()
        val covers = coverSizes()
        var total = maxOf(cache.cacheSpace, _songs.value.values.sumOf { it.bytes }) + covers.values.sum()
        if (total <= limitBytes) return
        val removed = mutableSetOf<String>()
        for (entry in _songs.value.values.filter { it.song.id !in keep }.sortedBy { it.lastPlayed }) {
            if (total <= limitBytes) break
            keysOf(entry.song.id).forEach(cache::removeResource)
            total -= entry.bytes
            removed += entry.song.id
            val coverId = entry.song.coverId
            if (coverId != null && _songs.value.values.none { it.song.id !in removed && it.song.coverId == coverId }) {
                total -= covers[coverId] ?: 0
            }
        }
        _songs.update { it - removed }
        save()
        dropUnusedCovers()
    }

    /**
     * Removes the audio no complete song owns (parts of skipped songs); only when nothing is being played or loaded,
     * as it may be written right now.
     */
    @Synchronized
    fun removeIncomplete(except: Set<String>) {
        loaded.await()
        val owned = _songs.value.values.map { it.key }.toSet()
        cache.keys.filter { it !in owned && songIdOf(it) !in except }.forEach(cache::removeResource)
        // Entries whose audio is gone (removed by hand, a broken file) are not offline anymore.
        val gone = _songs.value.values.filter { !isComplete(it.key) }.map { it.song.id }
        if (gone.isNotEmpty()) {
            _songs.update { it - gone.toSet() }
            save()
        }
        dropUnusedCovers()
    }

    /** Removes the covers no offline song uses anymore (and parts of covers whose loading was cut off). */
    @Synchronized
    private fun dropUnusedCovers() {
        val used = _songs.value.values.mapNotNull { it.song.coverId }.toSet()
        coversDir.listFiles()?.filter { it.extension != "jpg" || it.nameWithoutExtension !in used }?.forEach { it.delete() }
        refreshCovers()
    }

    /** [kept] and [coverBytes] as the covers folder is now. */
    private fun refreshCovers() {
        val sizes = coverSizes()
        kept.retainAll(sizes.keys)
        kept.addAll(sizes.keys)
        _coverBytes.value = sizes.values.sum()
    }

    /** The kept covers and their sizes, by cover ID. */
    private fun coverSizes(): Map<String, Long> =
        coversDir.listFiles()?.filter { it.extension == "jpg" }?.associate { it.nameWithoutExtension to it.length() }.orEmpty()

    private fun keysOf(songId: String) = cache.keys.filter { songIdOf(it) == songId }

    private fun load(): Map<String, CachedSong> = runCatching {
        if (indexFile.exists()) json.decodeFromString<List<CachedSong>>(indexFile.readText()).associateBy { it.song.id } else emptyMap()
    }.onFailure { Log.w("OfflineCache", "Cannot read the index", it) }.getOrDefault(emptyMap())

    private fun save() {
        runCatching {
            dir.mkdirs()
            val temp = File(indexFile.path + ".tmp")
            temp.writeText(json.encodeToString(_songs.value.values.toList()))
            if (!temp.renameTo(indexFile)) error("rename failed")
        }.onFailure { Log.w("OfflineCache", "Cannot save the index", it) }
    }

    companion object {
        /** The cache key of a song in a quality. */
        fun key(songId: String, quality: StreamQuality) = "$songId|${quality.name}"

        fun songIdOf(key: String) = key.substringBefore('|')

        fun qualityOf(key: String): StreamQuality =
            StreamQuality.entries.find { it.name == key.substringAfter('|', "") } ?: StreamQuality.Original
    }
}
