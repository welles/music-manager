package dev.welles.musicmanager.feature.player

import android.content.ContentProvider
import android.content.ContentValues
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
        val coverId = uri.lastPathSegment?.takeIf { ID.matches(it) } ?: throw FileNotFoundException(uri.toString())
        val size = uri.getQueryParameter("size")?.toIntOrNull()?.coerceIn(64, 1200) ?: DEFAULT_SIZE
        val file = File(context!!.cacheDir, "covers/$coverId-$size.jpg")
        if (!file.exists()) download(coverId, size, file)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun download(coverId: String, size: Int, file: File) {
        val deps = (context!!.applicationContext as PlayerHost).playerDependencies
        // Started for this request, the app has not read its server yet (a binder thread may wait for it).
        runCatching { runBlocking { withTimeout(SERVER_WAIT_MS) { deps.awaitServer() } } }
        val url = runCatching { deps.api.coverUrl(coverId, size) }.getOrNull() ?: throw FileNotFoundException("No server")
        try {
            deps.httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw FileNotFoundException("Cover $coverId: ${response.code}")
                file.parentFile!!.mkdirs()
                val temp = File(file.path + ".tmp")
                temp.outputStream().use { response.body.byteStream().copyTo(it) }
                temp.renameTo(file)
            }
        } catch (e: java.io.IOException) {
            Log.w("CoverProvider", "Cover $coverId not loaded", e)
            throw FileNotFoundException(e.message)
        }
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        private const val DEFAULT_SIZE = 600
        private const val SERVER_WAIT_MS = 5_000L

        /** Cover IDs of the server (`al-…`, `tr-…`, `ar-…`, playlists): no slashes, nothing else. */
        private val ID = Regex("[A-Za-z0-9_.:-]{1,200}")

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
