package dev.welles.musicmanager.feature.admin

import dev.welles.musicmanager.core.api.RetagPreview
import dev.welles.musicmanager.core.api.TagField
import org.junit.Assert.assertEquals
import org.junit.Test

class TagChangesTest {
    @Test
    fun onlyChangedTagsAreShownMatchingNamesWithoutCase() {
        val p = RetagPreview(
            entryId = 1, relativePath = "a.m4a",
            before = listOf(TagField("TITLE", listOf("One")), TagField("ARTIST", listOf("X")), TagField("GENRE", listOf("Rock"))),
            after = listOf(TagField("Title", listOf("One (Live)")), TagField("ARTIST", listOf("X")), TagField("DATE", listOf("2020"))),
        )
        assertEquals(
            listOf(Triple("TITLE", "One", "One (Live)"), Triple("GENRE", "Rock", ""), Triple("DATE", "", "2020")),
            tagChanges(p),
        )
    }
}
