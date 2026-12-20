package dev.skye.orcahandy.app

import org.junit.Assert.assertEquals
import org.junit.Test

class CamPowerWordsTest {
    @Test
    fun eachProblemSaysWhatToDo() {
        assertEquals("Side Cam is off its charger" to "Battery 64 %. Still filming.", camPowerWords("Side Cam", "unplugged", 64))
        assertEquals("Side Cam's battery is low" to "Battery 18 %. Plug it in.", camPowerWords("Side Cam", "low", 18))
        assertEquals(
            "Side Cam's charger can't keep up" to "Battery 59 % and falling while plugged in. Use a wall charger.",
            camPowerWords("Side Cam", "falling", 59),
        )
        assertEquals("The battery is falling while plugged in. Use a wall charger.", camPowerWords("Cam", "falling", null).second)
    }
}
