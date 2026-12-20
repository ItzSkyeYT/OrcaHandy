package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.Schnorr
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchnorrTest {
    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** BIP-340's own test vectors 0 and 1. */
    @Test
    fun theBipsVectors() {
        val sk0 = hex("0000000000000000000000000000000000000000000000000000000000000003")
        assertArrayEquals(hex("F9308A019258C31049344F85F89D5229B531C845836F99B08601F113BCE036F9"), Schnorr.publicKey(sk0))
        val sig0 = Schnorr.sign(ByteArray(32), sk0, ByteArray(32))
        assertArrayEquals(
            hex("E907831F80848D1069A5371B402410364BDF1C5F8307B0084C55F1CE2DCA821525F66A4A85EA8B71E482A74F382D2CE5EBEEE8FDB2172F477DF4900D310536C0"),
            sig0,
        )
        val sk1 = hex("B7E151628AED2A6ABF7158809CF4F3C762E7160F38B4DA56A784D9045190CFEF")
        val pk1 = Schnorr.publicKey(sk1)
        assertArrayEquals(hex("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659"), pk1)
        val msg1 = hex("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89")
        val aux1 = hex("0000000000000000000000000000000000000000000000000000000000000001")
        val sig1 = Schnorr.sign(msg1, sk1, aux1)
        assertArrayEquals(
            hex("6896BD60EEAE296DB48A229FF71DFE071BDE413E6D43F917DC8DCF8C78DE33418906D11AC976ABCCB20B091292BFF4EA897EFCB639EA871CFA95F6DE339E4B0A"),
            sig1,
        )
        assertTrue(Schnorr.verify(msg1, pk1, sig1))
    }

    @Test
    fun signAndVerifyAndRefuseForgeries() {
        val key = Schnorr.newSecretKey()
        val public = Schnorr.publicKey(key)
        val message = ByteArray(32) { it.toByte() }
        val signature = Schnorr.sign(message, key)
        assertTrue(Schnorr.verify(message, public, signature))
        assertFalse(Schnorr.verify(message.copyOf().also { it[0] = 9 }, public, signature))
        assertFalse(Schnorr.verify(message, Schnorr.publicKey(Schnorr.newSecretKey()), signature))
        assertFalse(Schnorr.verify(message, public, signature.copyOf().also { it[63] = (it[63] + 1).toByte() }))
    }
}
