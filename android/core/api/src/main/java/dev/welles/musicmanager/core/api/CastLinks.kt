package dev.welles.musicmanager.core.api

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl

/**
 * URLs a Cast device (Chromecast built into a speaker) loads by itself: it cannot send the app key or the Cloudflare
 * token, so each URL carries an expiry and a signature made with a key derived from the app key. The server checks
 * them the same way (`CastLinks` in `CastEndpoints.cs`); both must stay in step.
 */
object CastLinks {
    private const val PURPOSE = "music-manager-cast"
    const val SONG = "song"
    const val COVER = "cover"

    /** How long a URL stays valid: a queue on the speaker may run for a day or two (the server accepts up to 8). */
    const val VALIDITY_SECONDS = 7L * 24 * 60 * 60

    fun sign(appKey: String, kind: String, id: String, expires: Long): String {
        val key = hmac(appKey.toByteArray(), PURPOSE.toByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(key, "$kind:$id:$expires".toByteArray()))
    }

    /** `<base>/cast/songs/<id>/stream?exp=…&sig=…`: the original file. */
    fun streamUrl(base: HttpUrl, appKey: String, songId: String, expires: Long): HttpUrl =
        signed(base.newBuilder().addPathSegments("cast/songs").addPathSegment(songId).addPathSegment("stream"), appKey, SONG, songId, expires)

    /** `<base>/cast/covers/<id>?size=…&exp=…&sig=…`. */
    fun coverUrl(base: HttpUrl, appKey: String, coverId: String, size: Int, expires: Long): HttpUrl =
        signed(base.newBuilder().addPathSegments("cast/covers").addPathSegment(coverId).addQueryParameter("size", size.toString()),
            appKey, COVER, coverId, expires)

    private fun signed(builder: HttpUrl.Builder, appKey: String, kind: String, id: String, expires: Long): HttpUrl = builder
        .addQueryParameter("exp", expires.toString())
        .addQueryParameter("sig", sign(appKey, kind, id, expires))
        .build()

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
