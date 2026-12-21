package dev.skye.orcahandy.app.files

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterFileFetchTest {
    private val file = "a whole 3MF".encodeToByteArray()
    private val unreachable = IOException("No route to the printer.")

    private fun tunnelWrites(asked: MutableList<String>): (String, java.io.OutputStream) -> Long? = { serial, out ->
        asked += serial
        out.write(file)
        file.size.toLong()
    }

    @Test
    fun atHomeTheTunnelIsntAsked() {
        val out = ByteArrayOutputStream()
        val asked = mutableListOf<String>()
        val bytes = PrinterFileFetch.fetch(out, home = { it.write(file); file.size.toLong() }, tunnelSerial = { "SERIAL0001" }, tunnel = tunnelWrites(asked))
        assertEquals(file.size.toLong(), bytes)
        assertArrayEquals(file, out.toByteArray())
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aHomePrinterAwayFromHomeComesThroughTheTunnel() {
        val out = ByteArrayOutputStream()
        val asked = mutableListOf<String>()
        val bytes = PrinterFileFetch.fetch(out, home = { throw unreachable }, tunnelSerial = { "SERIAL0001" }, tunnel = tunnelWrites(asked))
        assertEquals(file.size.toLong(), bytes)
        assertArrayEquals(file, out.toByteArray())
        assertEquals(listOf("SERIAL0001"), asked)
    }

    @Test
    fun anAccountPrinterComesThroughTheTunnel() {
        val out = ByteArrayOutputStream()
        val asked = mutableListOf<String>()
        PrinterFileFetch.fetch(out, home = { null }, tunnelSerial = { "SERIAL0002" }, tunnel = tunnelWrites(asked))
        assertArrayEquals(file, out.toByteArray())
        assertEquals(listOf("SERIAL0002"), asked)
    }

    @Test
    fun aDownloadCutHalfwayIsntFinishedThroughTheTunnel() {
        val out = ByteArrayOutputStream()
        val asked = mutableListOf<String>()
        val error = runCatching {
            PrinterFileFetch.fetch(out, home = { it.write(file, 0, 4); throw unreachable }, tunnelSerial = { "SERIAL0001" }, tunnel = tunnelWrites(asked))
        }.exceptionOrNull()
        assertEquals(unreachable, error)
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun notOnTheAccountTheHomeNetworksErrorStands() {
        var serialAsked = false
        val error = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { throw unreachable }, tunnelSerial = { serialAsked = true; null }, tunnel = { _, _ -> error("not asked") })
        }.exceptionOrNull()
        assertEquals(unreachable, error)
        assertTrue(serialAsked)
    }

    @Test
    fun whenTheTunnelCantOpenEitherTheHomeNetworksErrorStands() {
        val error = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { throw unreachable }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> null })
        }.exceptionOrNull()
        assertEquals(unreachable, error)
        val thrown = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { throw unreachable }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> throw IOException("tunnel") })
        }.exceptionOrNull()
        assertEquals(unreachable, thrown)
    }

    @Test
    fun withTheHomeLinkDownTheTunnelGoesFirst() {
        val out = ByteArrayOutputStream()
        val asked = mutableListOf<String>()
        var homeAsked = 0
        val bytes = PrinterFileFetch.fetch(out, home = { homeAsked++; throw unreachable }, tunnelSerial = { "SERIAL0001" }, tunnel = tunnelWrites(asked), homeDown = { true })
        assertEquals(file.size.toLong(), bytes)
        assertArrayEquals(file, out.toByteArray())
        assertEquals(0, homeAsked)
        // The tunnel can't open: the home network is still tried, once, and its answer counts.
        val again = ByteArrayOutputStream()
        PrinterFileFetch.fetch(again, home = { homeAsked++; it.write(file); file.size.toLong() }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> null }, homeDown = { true })
        assertArrayEquals(file, again.toByteArray())
        assertEquals(1, homeAsked)
        // Both fail: the home network's error, and the tunnel isn't asked a second time.
        var tunnelAsked = 0
        val error = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { throw unreachable }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> tunnelAsked++; null }, homeDown = { true })
        }.exceptionOrNull()
        assertEquals(unreachable, error)
        assertEquals(1, tunnelAsked)
    }

    @Test
    fun aTunnelDownloadCutHalfwayIsntFinishedAtHome() {
        var homeAsked = false
        val error = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { homeAsked = true; 0L }, tunnelSerial = { "SERIAL0001" },
                tunnel = { _, sink -> sink.write(file, 0, 3); throw IOException("tunnel closed") }, homeDown = { true })
        }.exceptionOrNull()
        assertEquals(PrinterFileFetch.CUT_SHORT, error?.message)
        assertTrue(!homeAsked)
    }

    @Test
    fun aRefusalFromThePrinterIsTheAnswerOnEitherPath() {
        val refused = dev.skye.orcahandy.core.lan.FileServiceException("This file can only be printed, not opened.", 2)
        // At home: the printer said no; the tunnel isn't asked.
        var tunnelAsked = 0
        val atHome = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { throw refused }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> tunnelAsked++; 0L })
        }.exceptionOrNull()
        assertEquals(refused, atHome)
        assertEquals(0, tunnelAsked)
        // Through the tunnel first: its refusal stands; the home network isn't asked after it.
        var homeAsked = 0
        val viaTunnel = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { homeAsked++; 0L }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> throw refused }, homeDown = { true })
        }.exceptionOrNull()
        assertEquals(refused, viaTunnel)
        assertEquals(0, homeAsked)
        // An account printer (no home path): the tunnel's own refusal, not a generic "not reachable".
        val account = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { null }, tunnelSerial = { "SERIAL0002" }, tunnel = { _, _ -> throw refused })
        }.exceptionOrNull()
        assertEquals(refused, account)
    }

    @Test
    fun aPrinterNeitherPathKnowsIsUnreachable() {
        val error = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { null }, tunnelSerial = { null }, tunnel = { _, _ -> error("not asked") })
        }.exceptionOrNull()
        assertEquals(PrinterFileFetch.UNREACHABLE, error?.message)
        val noTunnel = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { null }, tunnelSerial = { "SERIAL0002" }, tunnel = { _, _ -> null })
        }.exceptionOrNull()
        assertEquals(PrinterFileFetch.UNREACHABLE, noTunnel?.message)
    }

    /** Bambu refusing, the camera open: the reason is what the screen says, not "didn't answer". */
    @Test
    fun whenTheTunnelCantOpenItsReasonIsWhatsThrown() {
        val busy = "Close the camera first: away from home it's one or the other."
        val timeout = java.io.IOException("No route to the printer.")
        for (away in listOf(true, false)) {
            val error = runCatching {
                PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { throw timeout }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> null }, homeDown = { away }, why = { busy })
            }.exceptionOrNull()
            assertEquals(busy, (error as PrinterFileFetch.NotNow).message)
        }
        // The tunnel opened and broke: that's no reason to wait, the errors stand.
        val broke = java.io.IOException("cut off")
        val error = runCatching {
            PrinterFileFetch.fetch(ByteArrayOutputStream(), home = { null }, tunnelSerial = { "SERIAL0001" }, tunnel = { _, _ -> throw broke }, why = { busy })
        }.exceptionOrNull()
        assertEquals(broke, error)
    }
}
