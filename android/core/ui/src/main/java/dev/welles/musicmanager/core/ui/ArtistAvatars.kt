package dev.welles.musicmanager.core.ui

import android.os.SystemClock
import coil3.network.HttpException
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import coil3.compose.AsyncImage

/** An artist for [ArtistAvatars]: its picture (null: none) and name (for the initials while there is no picture). */
data class AvatarArtist(val imageUrl: String?, val name: String)

/** A round artist picture; its initials while there is none (or it cannot be loaded). */
@Composable
fun ArtistAvatar(artist: AvatarArtist, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        // In dp, not sp: the initials must fit the circle at any font scale.
        val fontSize = with(LocalDensity.current) { (size * 0.42f).toSp() }
        Text(
            initials(artist.name), color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1,
            style = TextStyle(fontSize = fontSize, fontWeight = FontWeight.SemiBold),
        )
        val url = artist.imageUrl ?: return@Box
        // Bumped to load again: after a wait (see [missing]) a new request, as a failed one is not repeated by itself.
        var attempt by remember(url) { mutableIntStateOf(0) }
        val until = missing[url]?.until?.takeIf { it > SystemClock.elapsedRealtime() }
        if (until == null) {
            key(attempt) {
                AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { error ->
                    // Only "there is none (yet)" (404); a network error is tried again with the next showing.
                    val response = (error.result.throwable as? HttpException)?.response
                    if (response?.code == 404) {
                        val pending = response.headers["X-Artist-Image"] == "pending"
                        // Several rows of one artist fail together: the first sets the wait, the others keep it.
                        missing.compute(url) { _, before ->
                            if (before != null && before.until > SystemClock.elapsedRealtime()) before else Missing.after(before, pending)
                        }
                        attempt++
                    }
                })
            }
        } else {
            // Shown while waiting: asks again by itself, so a picture the server has found meanwhile appears.
            LaunchedEffect(url, until, attempt) {
                delay(until - SystemClock.elapsedRealtime())
                attempt++
            }
        }
    }
}

/**
 * The pictures of the [artists] (up to [MAX], overlapping) in front of [text], the artist line: wherever the app shows
 * who a song or album is by.
 */
@Composable
fun ArtistLine(
    artists: List<AvatarArtist>,
    text: String,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines: Int = 1,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        val shown = artists.take(MAX)
        if (shown.isNotEmpty()) {
            val ring = MaterialTheme.colorScheme.surface
            Box(Modifier.padding(end = 6.dp)) {
                // The first lies on top; each further one peeks out from behind it.
                shown.indices.reversed().forEach { i ->
                    ArtistAvatar(shown[i], size, Modifier.offset(x = size * 0.6f * i).border(1.dp, ring, CircleShape))
                }
                Box(Modifier.size(width = size + size * 0.6f * (shown.size - 1), height = size))
            }
        }
        Text(text, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

private const val MAX = 3

/**
 * Pictures the server had not got (404, which no image cache keeps), with until when they are not asked for again:
 * otherwise every row scrolled into view would ask anew. One the server is still looking up ("pending") comes soon, so
 * it is asked for again after seconds (longer each time, the lookups of a whole library can take minutes); one it found
 * none for only after minutes (it looks again in a while).
 */
private val missing = java.util.concurrent.ConcurrentHashMap<String, Missing>()

private class Missing(val until: Long, val tries: Int) {
    companion object {
        fun after(before: Missing?, pending: Boolean): Missing {
            val tries = if (pending) (before?.tries ?: 0) + 1 else 0
            val wait = if (pending) minOf(PENDING_MS shl (tries - 1).coerceAtMost(6), NONE_MS) else NONE_MS
            return Missing(SystemClock.elapsedRealtime() + wait, tries)
        }
    }
}

private const val PENDING_MS = 5_000L

private const val NONE_MS = 5 * 60_000L

/** "Alpha Band" → "AB", "Ølaf" → "Ø"; letters and digits only. */
fun initials(name: String): String =
    name.split(' ', '-', '_').mapNotNull { part -> part.firstOrNull { it.isLetterOrDigit() } }.take(2).joinToString("").uppercase()
