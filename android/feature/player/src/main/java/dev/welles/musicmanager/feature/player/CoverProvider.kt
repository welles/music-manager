package dev.welles.musicmanager.feature.player

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request

/**
 * Covers for those who cannot ask the server themselves: Android Auto, the lock screen and the system's media controls
 * get a `content://` URI and read the cover from here, while this provider fetches it with the app's client (app key,
 * Cloudflare token) and keeps it in the cache. Covers are not secret, so any app may read them.
 */
class CoverProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        authority = "${context!!.packageName}.covers"
        return true
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Covers are read-only")
        return ParcelFileDescriptor.open(file(context!!, uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        /**
         * Loads the cover [uri] names into the cache ahead, so it is there at once when it is asked for: the car shows
         * the old cover until it has read the new one. Blocks; nothing happens when it cannot be loaded.
         */
        fun prefetch(context: Context, uri: Uri) {
            if (uri.authority != authority) return
            runCatching { file(context, uri) }
        }

        /**
         * The file of the cover [uri] names: the one kept with an offline song (also without the server), else the
         * cached download, loaded first when it is not there yet.
         */
        private fun file(context: Context, uri: Uri): File {
            val coverId = uri.lastPathSegment?.takeIf { ID.matches(it) } ?: throw FileNotFoundException(uri.toString())
            (context.applicationContext as PlayerHost).playerDependencies.offline.coverFile(coverId)?.let { return it }
            // Two sizes only: any app may ask, and every size would be another download and cache file.
            val size = if ((uri.getQueryParameter("size")?.toIntOrNull() ?: DEFAULT_SIZE) <= SMALL_SIZE) SMALL_SIZE else DEFAULT_SIZE
            return downloaded(context, coverId, size)
        }

        /** The cover in [size] in the cache, downloaded first when it is not there yet. */
        private fun downloaded(context: Context, coverId: String, size: Int): File {
            val file = File(context.cacheDir, "covers/$coverId-$size.jpg")
            if (!file.exists()) download(context, coverId, size, file)
            return file
        }

        /**
         * The cover to keep with an offline song (the size the car shows): a file to copy; [CoverMissing] when the
         * server has none, null when it cannot be reached.
         */
        internal fun fetch(context: Context, coverId: String): File? {
            if (!ID.matches(coverId)) throw CoverMissing("Not a cover ID: $coverId")
            return try {
                downloaded(context, coverId, DEFAULT_SIZE)
            } catch (e: CoverMissing) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

        /** Whether [coverId] is a cover ID of the server (and safe as a file name). */
        fun isId(coverId: String): Boolean = ID.matches(coverId)

        private fun download(context: Context, coverId: String, size: Int, file: File) {
            val deps = (context.applicationContext as PlayerHost).playerDependencies
            // Started for this request, the app has not read its server yet (a binder thread may wait for it).
            runCatching { runBlocking { withTimeout(SERVER_WAIT_MS) { deps.awaitServer() } } }
            val url = runCatching { deps.api.coverUrl(coverId, size) }.getOrNull() ?: throw FileNotFoundException("No server")
            try {
                client(deps.httpClient).newCall(Request.Builder().url(url).build()).execute().use { response ->
                    // Only "not there" means the server has none; a refusal (expired token, a redirect) or a server
                    // error may pass, so that is like not reaching it.
                    if (response.code == 404 || response.code == 410) throw CoverMissing("Cover $coverId: ${response.code}")
                    if (!response.isSuccessful) throw FileNotFoundException("Cover $coverId: ${response.code}")
                    file.parentFile!!.mkdirs()
                    // A file of its own per download: the car, the system and the player may ask for the same cover at once.
                    val temp = File.createTempFile(file.name, ".tmp", file.parentFile)
                    try {
                        temp.outputStream().use { response.body.byteStream().copyTo(it) }
                        if (!temp.renameTo(file) && !file.exists()) throw FileNotFoundException("Cover $coverId not saved")
                    } finally {
                        temp.delete()
                    }
                }
            } catch (e: CoverMissing) {
                throw e
            } catch (e: java.io.IOException) {
                Log.w("CoverProvider", "Cover $coverId not loaded", e)
                throw FileNotFoundException(e.message)
            }
        }

        private const val DEFAULT_SIZE = 600
        private const val SMALL_SIZE = 200
        private const val SERVER_WAIT_MS = 3_000L

        /** Cover IDs of the server (`al-…`, `tr-…`, `ar-…`, playlists): no slashes, no dots alone, nothing else. */
        private val ID = Regex("(?=.*[A-Za-z0-9])[A-Za-z0-9_.:-]{1,200}")

        /** Short timeouts: the car waits on a binder thread, and its play/pause comes through the same ones. */
        @Volatile
        private var coverClient: okhttp3.OkHttpClient? = null

        private fun client(base: okhttp3.OkHttpClient) = coverClient ?: base.newBuilder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build().also { coverClient = it }

        /** Set when the app starts (providers are created before anything else). */
        @Volatile
        private var authority: String? = null

        fun uri(coverId: String?, size: Int = DEFAULT_SIZE): Uri? {
            val auth = authority ?: return null
            if (coverId == null || !ID.matches(coverId)) return null
            return Uri.Builder().scheme("content").authority(auth).appendPath(coverId).appendQueryParameter("size", size.toString()).build()
        }
    }
}

/** The server answered, but has no such cover (or refuses it): trying again does not help. */
class CoverMissing(message: String) : FileNotFoundException(message)
