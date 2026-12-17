package dev.welles.musicmanager.feature.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueTransferTest {
    private val ok: (String) -> Boolean = { !it.startsWith("x") }

    /** A song in the queue twice: the one that plays stays current, not its first entry. */
    @Test
    fun keepsTheCurrentEntryOfASongQueuedTwice() {
        assertEquals(Triple(listOf("a", "b", "a"), 2, true), QueueTransfer.playable(listOf("a", "b", "a"), 2, ok))
    }

    @Test
    fun leavesOutWhatCannotPlay() {
        // Before the current one: the index moves down with it.
        assertEquals(Triple(listOf("a", "b"), 1, true), QueueTransfer.playable(listOf("x1", "a", "b"), 2, ok))
        // The current one itself: the next one plays, from its start.
        assertEquals(Triple(listOf("a", "b"), 1, false), QueueTransfer.playable(listOf("a", "x1", "b"), 1, ok))
        assertEquals(Triple(listOf("a"), 0, false), QueueTransfer.playable(listOf("a", "x1"), 1, ok))
        assertEquals(Triple(emptyList<String>(), C.INDEX_UNSET, false), QueueTransfer.playable(listOf("x1"), 0, ok))
    }
}
