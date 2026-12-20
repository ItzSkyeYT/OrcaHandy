package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.app.ui.lengthWords
import org.junit.Assert.assertEquals
import org.junit.Test

class LengthWordsTest {
    @Test
    fun aVideosLengthInSecondsThenMinutes() {
        assertEquals("0s", lengthWords(0))
        assertEquals("21s", lengthWords(21_400))
        assertEquals("22s", lengthWords(21_800))
        assertEquals("1m 00s", lengthWords(59_600))
        assertEquals("1m 05s", lengthWords(65_000))
        assertEquals("12m 30s", lengthWords(750_000))
    }
}
