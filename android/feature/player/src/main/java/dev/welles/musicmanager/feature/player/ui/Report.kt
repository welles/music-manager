package dev.welles.musicmanager.feature.player.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.welles.musicmanager.core.api.Report
import dev.welles.musicmanager.core.api.Song
import dev.welles.musicmanager.feature.player.SongActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The snackbar of a report: its song and the reports its "Rückgängig" takes back. */
private class ReportVisuals(val songId: String, override val message: String, report: Report) : SnackbarVisuals {
    override val actionLabel = "Rückgängig"
    override val withDismissAction = true
    override val duration = SnackbarDuration.Long

    /** Only touched on the main thread (all reports run there). */
    val reports = mutableListOf(report)
}

/**
 * Reports [song] and offers to take it back. The snackbar is the only confirmation: reporting is quick and harmless,
 * a wrong tap is undone right there. Each snackbar holds its own reports: reporting the song again while its snackbar
 * shows adds to that one, so its "Rückgängig" takes back both; otherwise the new one waits for its turn.
 */
suspend fun reportWithUndo(actions: SongActions, song: Song, note: String?, snackbar: SnackbarHostState) {
    val result = actions.report(song, note)
    if (result == null) {
        // A report of this song is still on its way; a note must not vanish silently.
        if (!note.isNullOrBlank()) snackbar.showSnackbar("Meldung läuft noch – Notiz bitte gleich noch einmal senden")
        return
    }
    val report = result.getOrElse {
        snackbar.showSnackbar("Nicht gemeldet: ${it.message}")
        return
    }
    val showing = snackbar.currentSnackbarData?.visuals as? ReportVisuals
    if (showing?.songId == song.id) {
        showing.reports += report
        return
    }
    val text = if (note.isNullOrBlank()) "Gemeldet: ${song.title}" else "Gemeldet mit Notiz: ${song.title}"
    val visuals = ReportVisuals(song.id, text, report)
    if (snackbar.showSnackbar(visuals) == SnackbarResult.ActionPerformed) {
        snackbar.showSnackbar(actions.withdrawAll(visuals.reports) ?: "Meldung zurückgenommen")
    }
}

/**
 * The report button of the player: a tap reports the song, a long press asks for a note first. [scope] must outlive
 * the player screen (the snackbar with "Rückgängig" stays when the player is closed).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReportButton(song: Song, actions: SongActions, snackbar: SnackbarHostState, scope: CoroutineScope) {
    val reportedSongs by actions.reported.collectAsStateWithLifecycle()
    val reported = reportedSongs[song.id] ?: song.reported
    // The song the dialog was opened for: the player may go on to the next one while the note is typed.
    var noteFor by remember { mutableStateOf<Song?>(null) }
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = "Melden",
                onLongClickLabel = "Mit Notiz melden",
                onLongClick = { noteFor = song },
                onClick = { scope.launch { reportWithUndo(actions, song, null, snackbar) } },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Filled while the song has an open report, like the heart of a favorite.
        Icon(
            if (reported) Icons.Filled.Flag else Icons.Outlined.Flag,
            if (reported) "Gemeldet – erneut melden" else "Melden",
            tint = if (reported) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    noteFor?.let { target ->
        ReportDialog(target, onDismiss = { noteFor = null }) { note ->
            noteFor = null
            scope.launch { reportWithUndo(actions, target, note, snackbar) }
        }
    }
}

/** Asks for an optional note to the report ("Knackser bei 1:20", "falsche Version"). */
@Composable
fun ReportDialog(song: Song, onDismiss: () -> Unit, onReport: (String?) -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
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
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        },
        confirmButton = { TextButton(onClick = { onReport(note.trim().ifEmpty { null }) }) { Text("Melden") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** The server keeps notes up to 2000 characters. */
private const val MAX_NOTE = 2000
