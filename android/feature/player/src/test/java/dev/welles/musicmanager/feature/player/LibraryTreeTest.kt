package dev.welles.musicmanager.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryTreeTest {
    @Test
    fun aSongInAFolderKnowsItsFolder() {
        assertEquals("album:al-1" to "tr-2", LibraryTree.songInFolder("album:al-1|tr-2"))
        // A search query may contain anything; the song is after the last separator.
        assertEquals("search:a|b" to "tr-3", LibraryTree.songInFolder("search:a|b|tr-3"))
    }

    @Test
    fun foldersAndSongsOfTheAppAreNoSongsInFolders() {
        assertNull(LibraryTree.songInFolder("album:al-1"))
        assertNull(LibraryTree.songInFolder("tr-1"))
        assertNull(LibraryTree.songInFolder("album:al-1|"))
        assertNull(LibraryTree.songInFolder("|tr-1"))
    }
}
