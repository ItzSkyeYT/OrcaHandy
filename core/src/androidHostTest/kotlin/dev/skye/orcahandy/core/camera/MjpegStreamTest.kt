package dev.skye.orcahandy.core.camera

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MjpegStreamTest {
    /** A fake JPEG: the real start and end markers around bytes that could confuse a sloppy parser. */
    private fun jpeg(seed: Int, size: Int = 300): ByteArray = ByteArray(size) { ((it * 31 + seed) and 0xFF).toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xD8.toByte()
        it[size - 2] = 0xFF.toByte()
        it[size - 1] = 0xD9.toByte()
    }

    private fun stream(vararg parts: ByteArray): ByteArrayInputStream = ByteArrayInputStream(ByteArrayOutputStream().also { out -> parts.forEach(out::write) }.toByteArray())

    private fun text(value: String) = value.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun readsPartsWithContentLength() {
        val a = jpeg(1)
        val b = jpeg(2, 500)
        val reader = MjpegStream(
            stream(
                text("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${a.size}\r\n\r\n"), a,
                text("\r\n--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${b.size}\r\n\r\n"), b,
                text("\r\n--frame--\r\n"),
            ),
        )
        assertArrayEquals(a, reader.nextFrame())
        assertArrayEquals(b, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test
    fun readsPartsWithoutContentLengthByScanningForTheBoundary() {
        val a = jpeg(3)
        val b = jpeg(4)
        val c = jpeg(5)
        val reader = MjpegStream(
            stream(
                text("--myboundary\r\nContent-Type: image/jpeg\r\n\r\n"), a,
                text("\r\n--myboundary\r\nContent-Type: image/jpeg\r\n\r\n"), b,
                text("\r\n--myboundary\r\nContent-Type: image/jpeg\r\n\r\n"), c,
                text("\r\n--myboundary--\r\n"),
            ),
        )
        assertArrayEquals(a, reader.nextFrame())
        assertArrayEquals(b, reader.nextFrame())
        assertArrayEquals(c, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test
    fun skipsAPreambleBeforeTheFirstBoundaryAndAcceptsBareNewlines() {
        val a = jpeg(6)
        val b = jpeg(7)
        val reader = MjpegStream(
            stream(
                text("HTTP noise\n\n--cam\nContent-Length: ${a.size}\n\n"), a,
                text("\n--cam\nContent-Length: ${b.size}\n\n"), b,
                text("\n--cam\n"),
            ),
        )
        assertArrayEquals(a, reader.nextFrame())
        assertArrayEquals(b, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test
    fun aBodyThatStartsWithHeadersUsesTheContentTypeBoundary() {
        val a = jpeg(12)
        val b = jpeg(13, 400)
        val reader = MjpegStream(
            stream(
                text("Content-Type: image/jpeg\r\nContent-Length: ${a.size}\r\n\r\n"), a,
                text("\r\n--myboundary\r\nContent-Type: image/jpeg\r\n\r\n"), b,
                text("\r\n--myboundary--\r\n"),
            ),
            boundaryHint = MjpegStream.boundaryFrom("multipart/x-mixed-replace; boundary=\"--myboundary\""),
        )
        assertArrayEquals(a, reader.nextFrame())
        assertArrayEquals(b, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test
    fun theBoundaryIsReadFromTheContentType() {
        assertEquals("frame", MjpegStream.boundaryFrom("multipart/x-mixed-replace;boundary=frame"))
        assertEquals("frame", MjpegStream.boundaryFrom("multipart/x-mixed-replace; boundary=\"--frame\""))
        assertNull(MjpegStream.boundaryFrom("image/jpeg"))
        assertNull(MjpegStream.boundaryFrom(null))
    }

    @Test
    fun aBoundaryWrittenWithExtraDashesStillWorks() {
        val a = jpeg(8)
        val reader = MjpegStream(stream(text("----boundary\r\nContent-Length: ${a.size}\r\n\r\n"), a, text("\r\n----boundary--\r\n")))
        assertArrayEquals(a, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test
    fun skipsPartsThatAreNotPictures() {
        val a = jpeg(9)
        val reader = MjpegStream(
            stream(
                text("--b\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n\r\nhello"),
                text("\r\n--b\r\nContent-Length: ${a.size}\r\n\r\n"), a,
                text("\r\n--b--\r\n"),
            ),
        )
        assertArrayEquals(a, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test
    fun theLastPictureOfAStreamThatJustStopsIsStillDelivered() {
        val a = jpeg(10)
        val reader = MjpegStream(stream(text("--b\r\nContent-Type: image/jpeg\r\n\r\n"), a))
        assertArrayEquals(a, reader.nextFrame())
        assertNull(reader.nextFrame())
    }

    @Test(expected = IOException::class)
    fun aPictureCutOffInTheMiddleIsAnError() {
        val a = jpeg(11)
        MjpegStream(stream(text("--b\r\nContent-Length: ${a.size}\r\n\r\n"), a.copyOf(100))).nextFrame()
    }

    @Test(expected = IOException::class)
    fun aHugePictureWithoutLengthIsRefused() {
        val reader = MjpegStream(stream(text("--b\r\n\r\n"), ByteArray(5000) { 7 }), maxFrameBytes = 1000)
        reader.nextFrame()
    }

    @Test
    fun aLengthAboveTheCapFallsBackToScanningAndIsRefusedThere() {
        val reader = MjpegStream(stream(text("--b\r\nContent-Length: 99999999\r\n\r\n"), ByteArray(2000) { 7 }), maxFrameBytes = 1000)
        var failed = false
        try {
            reader.nextFrame()
        } catch (expected: IOException) {
            failed = true
        }
        assertEquals(true, failed)
    }

    @Test(expected = IOException::class)
    fun aLineThatNeverEndsIsRefused() {
        MjpegStream(stream(text("--b\r\n" + "X".repeat(20_000)))).nextFrame()
    }
}
