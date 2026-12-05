package dev.welles.musicmanager

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import dev.welles.musicmanager.feature.player.OfflineCache
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Covers of offline songs from the phone: the kept copy (as large as the car shows it) instead of the server's, so
 * they show without the server too. Larger ones (the player's big cover) still come from the server while it can be
 * reached, the kept copy only when it cannot.
 */
class OfflineCoverInterceptor(private val offline: () -> OfflineCache) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url = (chain.request.data as? String)?.toHttpUrlOrNull() ?: return chain.proceed()
        val at = url.pathSegments.indexOf("covers")
        val coverId = url.pathSegments.getOrNull(at + 1)?.takeIf { at >= 0 } ?: return chain.proceed()
        val file = offline().coverFile(coverId) ?: return chain.proceed()
        val kept = suspend { chain.withRequest(chain.request.newBuilder().data(file).build()).proceed() }
        val size = url.queryParameter("size")?.toIntOrNull()
        // The kept copy gone meanwhile (removed while loading) or unreadable: the server's, as without it.
        if (size != null && size <= KEPT_SIZE) return kept().takeIf { it !is ErrorResult } ?: chain.proceed()
        val result = chain.proceed()
        return if (result is ErrorResult) kept() else result
    }

    private companion object {
        /** The size covers are kept in ([dev.welles.musicmanager.feature.player.CoverProvider]). */
        const val KEPT_SIZE = 600
    }
}
