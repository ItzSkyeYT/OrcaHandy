package dev.skye.orcahandy.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest
import kotlin.random.Random

class DigestsTest {
    @Test
    fun knownAnswers() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", Digests.md5(ByteArray(0)).hexString())
        assertEquals("9e107d9d372bb6826bd81d3542a419d6", Digests.md5("The quick brown fox jumps over the lazy dog".encodeToByteArray()).hexString())
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Digests.sha256(ByteArray(0)).hexString())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Digests.sha256("abc".encodeToByteArray()).hexString())
    }

    @Test
    fun matchMessageDigestAcrossBlockSizes() {
        val random = Random(1212)
        for (size in (0..200) + listOf(447, 448, 511, 512, 1000, 4096)) {
            val bytes = random.nextBytes(size)
            assertArrayEquals("md5 $size", MessageDigest.getInstance("MD5").digest(bytes), Digests.md5(bytes))
            assertArrayEquals("sha256 $size", MessageDigest.getInstance("SHA-256").digest(bytes), Digests.sha256(bytes))
        }
    }

    @Test
    fun md5PieceByPieceMatchesMessageDigest() {
        // An upload's MD5 comes in pieces of any size (the printer's 255 KiB, a short last one).
        val random = Random(1313)
        for (size in listOf(0, 1, 55, 56, 63, 64, 65, 119, 120, 128, 1000, 70_000)) {
            val bytes = random.nextBytes(size)
            val md5 = Digests.Md5()
            var at = 0
            while (at < size) {
                val n = minOf(random.nextInt(1, 200), size - at)
                md5.update(bytes, at, n)
                at += n
            }
            assertArrayEquals("md5 in pieces $size", MessageDigest.getInstance("MD5").digest(bytes), md5.digest())
        }
    }
}
