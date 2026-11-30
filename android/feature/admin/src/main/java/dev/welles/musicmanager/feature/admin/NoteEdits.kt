package dev.welles.musicmanager.feature.admin

import androidx.compose.runtime.mutableStateMapOf
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.MusicManagerApi
import dev.welles.musicmanager.core.api.ReportItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Notes typed on the reports page, saved shortly after typing stops.
 *
 * A card shows, in this order: its unsaved edit; the text it saved last, as long as the list still shows the note it
 * replaced (the list is not loaded again after every save); the note as the server has it. So a note added meanwhile
 * (a report with a note from the player) shows, and an old text never overwrites it.
 *
 * Saving runs in [scope], which outlives the page and the activity (rotation): a note typed just before leaving is
 * still saved. Everything that touches the maps runs on [main].
 */
class NoteEdits(
    private val api: MusicManagerApi,
    private val scope: CoroutineScope,
    /** Where errors go; the page sets it again after a rotation (the old page's scope is gone). */
    var onError: (String) -> Unit,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val delayMs: Long = NOTE_DELAY_MS,
) {
    /** Edits not saved yet, by report. */
    val pending = mutableStateMapOf<Int, String>()

    /** Saved texts by report, with the server note they replaced. */
    private val saved = mutableStateMapOf<Int, Pair<String, String?>>()
    private val timers = mutableMapOf<Int, Job>()

    fun text(report: ReportItem): String {
        pending[report.id]?.let { return it }
        saved[report.id]?.let { (text, replaced) -> if (report.note == replaced) return text }
        return report.note.orEmpty()
    }

    fun edit(report: ReportItem, text: String) {
        pending[report.id] = text
        timers.remove(report.id)?.cancel()
        timers[report.id] = scope.launch(main) {
            delay(delayMs)
            timers.remove(report.id)
            write(report.id, report.note)
        }
    }

    /** Saves the edit of a report now (before it is settled or its song goes); false when that failed. */
    suspend fun save(report: ReportItem): Boolean = withContext(main) {
        timers.remove(report.id)?.cancel()
        write(report.id, report.note)
    }

    /** Stops the pending save of a report (it is being deleted); [drop] forgets the edit once that worked. */
    fun hold(id: Int) {
        timers.remove(id)?.cancel()
    }

    /** Forgets the edit of a report that was deleted. */
    fun drop(id: Int) {
        timers.remove(id)?.cancel()
        pending.remove(id)
        saved.remove(id)
    }

    /** Saves every edit now, e.g. when the page is left. */
    fun saveAll(notes: Map<Int, String?>) {
        pending.keys.toList().forEach { id ->
            timers.remove(id)?.cancel()
            scope.launch(main) { write(id, notes[id]) }
        }
    }

    private suspend fun write(id: Int, serverNote: String?): Boolean {
        val text = pending[id] ?: return true
        return try {
            api.updateReport(id, note = text)
            saved[id] = text to serverNote
            // Only forget the edit if nothing was typed while it was saved.
            if (pending[id] == text) pending.remove(id)
            true
        } catch (e: ApiException) {
            onError("Notiz nicht gespeichert: ${e.message}")
            false
        }
    }

    companion object {
        const val NOTE_DELAY_MS = 800L
    }
}
