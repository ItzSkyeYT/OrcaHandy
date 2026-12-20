package dev.skye.orcahandy.cam

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayTargetTest {
    /** The access code is held only during a viewing; it must never reach a log line. */
    @Test
    fun theAccessCodeNeverShowsInItsText() {
        val target = RelayTarget(host = "192.168.1.20", serial = "22E00TEST000001", accessCode = "12345678", certificateSha256 = "ab".repeat(32))
        val text = target.toString()
        assertFalse(text.contains("12345678"))
        assertFalse(text.contains("192.168.1.20"))
        assertTrue(text.contains("0001"))
    }

    /** Another printer, or a new code, starts a new relay (CamRemote compares targets). */
    @Test
    fun aNewCodeIsAnotherTarget() {
        val a = RelayTarget("192.168.1.20", "S1", "11111111", null)
        assertNotEquals(a, a.copy(accessCode = "22222222"))
        assertNotEquals(a, a.copy(serial = "S2"))
    }
}
