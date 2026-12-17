package dev.welles.musicmanager.feature.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.cast.MediaRouteButton
import androidx.media3.common.util.UnstableApi
import androidx.mediarouter.media.MediaRouter

/**
 * The Cast button: lists the Cast devices in the network (e.g. a JBL Link speaker); choosing one moves the queue there,
 * choosing it again offers to stop casting (the music then goes on on the phone). Hidden while Cast is not available.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun CastButton(modifier: Modifier = Modifier) = MediaRouteButton(modifier)

/** "Läuft auf …" with the speaker's name, while the player plays on a Cast device. */
@Composable
fun CastTarget(remote: Boolean, modifier: Modifier = Modifier) {
    if (!remote) return
    val context = LocalContext.current
    // Read when the music moved there; the name of a chosen route does not change meanwhile.
    val name = remember(remote) { runCatching { MediaRouter.getInstance(context).selectedRoute.name }.getOrNull() }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Speaker, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            if (name.isNullOrBlank()) "Läuft auf dem Lautsprecher" else "Läuft auf $name",
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
