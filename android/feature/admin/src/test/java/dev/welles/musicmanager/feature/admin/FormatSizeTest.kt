package dev.welles.musicmanager.feature.admin

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatSizeTest {
    @Test
    fun sizesUseBinaryUnitsAndGermanDecimals() {
        assertEquals("512 B", formatSize(512))
        assertEquals("1,5 KB", formatSize(1536))
        assertEquals("150 MB", formatSize(150L * 1024 * 1024))
        assertEquals("2,0 GB", formatSize(2L * 1024 * 1024 * 1024))
    }
}
