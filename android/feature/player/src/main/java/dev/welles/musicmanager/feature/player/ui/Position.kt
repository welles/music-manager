package dev.welles.musicmanager.feature.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import dev.welles.musicmanager.feature.player.PlayerConnection
import kotlinx.coroutines.delay

/**
 * The playback position, read from the player twice a second while it plays (and once when it stops). A seek sets it
 * directly, as a seek while paused changes nothing else the screen would notice.
 */
@Composable
internal fun rememberPosition(connection: PlayerConnection, playing: Boolean): MutableLongState {
    val position = remember { mutableLongStateOf(connection.positionMs) }
    LaunchedEffect(playing, connection.state.value.song?.id) {
        do {
            position.longValue = connection.positionMs
            delay(500)
        } while (playing)
    }
    return position
}
