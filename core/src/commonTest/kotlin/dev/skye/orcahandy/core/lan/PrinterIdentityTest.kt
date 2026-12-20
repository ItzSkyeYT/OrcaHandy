package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.hexString
import dev.skye.orcahandy.core.net.NetworkException
import dev.skye.orcahandy.core.net.describeConnectionFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrinterIdentityTest {
    private val der = "a printer's certificate".encodeToByteArray()
    private val fingerprint = Digests.sha256(der).hexString()

    @Test
    fun firstUseRecordsTheFingerprintAndLaterUseRequiresIt() {
        var seen: String? = null
        assertNull(PrinterIdentity.refusal(der, "01P00A000000001", null, null, null) { seen = it })
        assertEquals(fingerprint, seen)
        assertNull(PrinterIdentity.refusal(der, "01P00A000000001", null, fingerprint.uppercase(), null))
        val changed = PrinterIdentity.refusal(der, "01P00A000000001", null, "00".repeat(32), null)!!
        assertTrue(changed.startsWith(PrinterIdentity.IDENTITY_CHANGED), changed)
    }

    @Test
    fun theSerialMustBeNamed() {
        assertNull(PrinterIdentity.refusal(der, "01p00a000000001", null, null, "01P00A000000001"))
        assertNull(PrinterIdentity.refusal(der, null, "CN=01P00A000000001, O=BBL", null, "01P00A000000001"))
        val other = PrinterIdentity.refusal(der, "01P00A000000002", "CN=01P00A000000002", null, "01P00A000000001")!!
        assertTrue(other.startsWith(PrinterIdentity.SERIAL_MISMATCH), other)
    }

    @Test
    fun failuresAreDescribedAsOnAndroid() {
        assertEquals("The printer didn't answer. Is it switched on?", describeConnectionFailure(NetworkException(NetworkException.Kind.TIMEOUT, "x")))
        assertEquals("Could not reach the printer. Check its IP address.",
            describeConnectionFailure(NetworkException(NetworkException.Kind.REFUSED, "x")))
        assertEquals("Printer identity changed. Its certificate is new.",
            describeConnectionFailure(NetworkException(NetworkException.Kind.TLS, PrinterIdentity.refusal(der, null, null, "00", null)!!)))
        assertEquals("Could not connect to the printer.", describeConnectionFailure(IllegalStateException("?")))
    }
}
