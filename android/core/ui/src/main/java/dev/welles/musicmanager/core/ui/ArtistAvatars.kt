package dev.welles.musicmanager.core.ui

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
        val url = artist.imageUrl
        if (url != null && url !in missing) {
            AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { missing += url })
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
 * Pictures the server has not got (404, which no image cache keeps): not asked for again while the app runs, or every
 * row scrolled into view would ask anew.
 */
private val missing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** "Alpha Band" → "AB", "Ølaf" → "Ø"; letters and digits only. */
fun initials(name: String): String =
    name.split(' ', '-', '_').mapNotNull { part -> part.firstOrNull { it.isLetterOrDigit() } }.take(2).joinToString("").uppercase()
