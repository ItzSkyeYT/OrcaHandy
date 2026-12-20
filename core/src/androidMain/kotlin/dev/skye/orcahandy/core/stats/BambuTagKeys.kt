package dev.skye.orcahandy.core.stats

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The keys that open a Bambu roll's tag for reading ([BambuTag]): sixteen of six bytes, one per sector, made from the
 * tag's own id with HKDF-SHA256, as published by the Bambu Research Group (RFID-Tag-Guide, deriveKeys.py).
 */
object BambuTagKeys {
    private val SALT = byteArrayOf(
        0x9A.toByte(), 0x75, 0x9C.toByte(), 0xF2.toByte(), 0xC4.toByte(), 0xF7.toByte(), 0xCA.toByte(), 0xFF.toByte(),
        0x22, 0x2C, 0xB9.toByte(), 0x76, 0x9B.toByte(), 0x41, 0xBC.toByte(), 0x96.toByte(),
    )
    private val INFO = "RFID-A\u0000".encodeToByteArray()
    private const val SECTORS = 16
    private const val KEY = 6

    /** Sector i's key at i, for the tag with [uid]. */
    fun of(uid: ByteArray): List<ByteArray> {
        val seed = hmac(SALT, uid)
        var block = ByteArray(0)
        var all = ByteArray(0)
        var n = 1
        while (all.size < SECTORS * KEY) {
            block = hmac(seed, block + INFO + n.toByte())
            all += block
            n++
        }
        return List(SECTORS) { all.copyOfRange(it * KEY, (it + 1) * KEY) }
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
