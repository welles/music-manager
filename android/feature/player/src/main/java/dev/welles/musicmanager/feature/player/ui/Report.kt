package dev.welles.musicmanager.feature.player.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.feature.player.SongActions
import kotlinx.coroutines.launch

/**
 * Reports [song] and offers to take it back. The snackbar is the only confirmation: reporting is quick and harmless,
 * a wrong tap is undone right there.
 */
suspend fun reportWithUndo(actions: SongActions, song: Song, note: String?, snackbar: SnackbarHostState) {
    actions.report(song, note).fold(
        onSuccess = { report ->
            val text = if (note.isNullOrBlank()) "Gemeldet: ${song.title}" else "Gemeldet mit Notiz: ${song.title}"
            if (snackbar.showSnackbar(text, actionLabel = "Rückgängig", withDismissAction = true) == SnackbarResult.ActionPerformed) {
                snackbar.showSnackbar(actions.withdraw(report) ?: "Meldung zurückgenommen")
            }
        },
        onFailure = { snackbar.showSnackbar("Nicht gemeldet: ${it.message}") },
    )
}

/** The report button of the player: a tap reports the song, a long press asks for a note first. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReportButton(song: Song, actions: SongActions, snackbar: SnackbarHostState) {
    val scope = rememberCoroutineScope()
    var askNote by remember { mutableStateOf(false) }
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = "Melden",
                onLongClickLabel = "Mit Notiz melden",
                onLongClick = { askNote = true },
                onClick = { scope.launch { reportWithUndo(actions, song, null, snackbar) } },
            )
            .semantics { onLongClick("Mit Notiz melden") { askNote = true; true } },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Flag, "Melden (lange drücken für eine Notiz)", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (askNote) {
        ReportDialog(song, onDismiss = { askNote = false }) { note ->
            askNote = false
            scope.launch { reportWithUndo(actions, song, note, snackbar) }
        }
    }
}

/** Asks for an optional note to the report ("Knackser bei 1:20", "falsche Version"). */
@Composable
fun ReportDialog(song: Song, onDismiss: () -> Unit, onReport: (String?) -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("„${song.title}“ melden") },
        text = {
            Column {
                Text("Der Titel kommt auf die Liste „Meldungen“ im Music Manager.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    note, { if (it.length <= MAX_NOTE) note = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text("Notiz (optional)") }, placeholder = { Text("z. B. Knackser bei 1:20") }, minLines = 2,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onReport(note.trim().ifEmpty { null }) }) { Text("Melden") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** The server keeps notes up to 2000 characters. */
private const val MAX_NOTE = 2000
