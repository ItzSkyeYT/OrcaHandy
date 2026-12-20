@file:OptIn(ExperimentalForeignApi::class)

package dev.skye.orcahandy.core.net

import dev.skye.orcahandy.core.lan.MqttClient
import dev.skye.orcahandy.core.lan.MqttException
import dev.skye.orcahandy.core.lan.MqttPackets
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * AppleNetworkConnection in the iOS simulator. The first two need nothing; the rest talk to tools/fake_printer.py
 * (its test serial and access code) when ORCAHANDY_FAKE_PRINTER is "host:port" and ORCAHANDY_FAKE_PRINTER_SHA256 is
 * the fingerprint it prints; pass them as SIMCTL_CHILD_ORCAHANDY_FAKE_PRINTER and so on. In a Mac virtual machine the
 * host's own 127.0.0.1 is 10.0.2.2, so the fake printer can listen there without opening anything on the network.
 */
class AppleNetworkConnectionTest {
    private val fakePrinter: Pair<String, Int>? =
        getenv("ORCAHANDY_FAKE_PRINTER")?.toKString()?.takeIf { it.isNotBlank() }?.let {
            it.substringBeforeLast(':') to it.substringAfterLast(':').toInt()
        }
    private val fakeFingerprint: String? = getenv("ORCAHANDY_FAKE_PRINTER_SHA256")?.toKString()

    private fun fake(): Pair<String, Int>? {
        if (fakePrinter == null) println("ORCAHANDY_FAKE_PRINTER is not set: the fake printer test is skipped.")
        return fakePrinter
    }

    private fun openFake(check: PrinterTlsCheck): AppleNetworkConnection {
        val (host, port) = fakePrinter!!
        return AppleNetworkConnection.open(host, port, 5_000, check)
    }

    @Test
    fun aClosedPortIsRefused() {
        val error = assertFailsWith<NetworkException> { AppleNetworkConnection.open("127.0.0.1", 1, 3_000) }
        assertEquals(NetworkException.Kind.REFUSED, error.kind, error.message)
        assertEquals("Could not reach the printer. Check the IP address and that the printer is on.", describeConnectionFailure(error))
    }

    @Test
    fun anUnknownNameIsReported() {
        val error = assertFailsWith<NetworkException> { AppleNetworkConnection.open("no-such-printer.invalid", 8883, 5_000) }
        assertEquals(NetworkException.Kind.UNKNOWN_HOST, error.kind, error.message)
    }

    @Test
    fun mqttOverTlsReachesTheFakePrinter() {
        val (host, port) = fake() ?: return
        var fingerprint: String? = null
        val messages = Channel<String>(Channel.UNLIMITED)
        val client = MqttClient(
            open = { AppleNetworkConnection.open(host, port, 5_000, PrinterTlsCheck(null, SERIAL) { fingerprint = it }) },
            clientId = "orcahandy-ios-test",
            username = "bblp",
            password = ACCESS_CODE.encodeToByteArray(),
            describeFailure = ::describeConnectionFailure,
        )
        client.connect(onMessage = { _, payload -> messages.trySend(payload.decodeToString()) }, onClosed = {})
        try {
            runBlocking {
                client.subscribe("device/$SERIAL/report")
                client.publish("device/$SERIAL/request", """{"pushing":{"sequence_id":"1","command":"pushall"}}""".encodeToByteArray())
                val report = withTimeout(10_000) { messages.receive() }
                assertTrue(report.contains("\"print\""), report.take(200))
            }
        } finally {
            client.close()
        }
        println("Fake printer over TLS from the iOS simulator: a report came; fingerprint $fingerprint")
        assertNotNull(fingerprint)
        assertEquals(64, fingerprint!!.length)
        fakeFingerprint?.let { assertEquals(it.lowercase(), fingerprint!!.lowercase()) }
    }

    @Test
    fun aWrongAccessCodeIsTheBrokersRefusal() {
        val (host, port) = fake() ?: return
        val client = MqttClient(
            open = { AppleNetworkConnection.open(host, port, 5_000, PrinterTlsCheck(null, SERIAL)) },
            clientId = "orcahandy-ios-test",
            username = "bblp",
            password = "wrongcod".encodeToByteArray(),
            describeFailure = ::describeConnectionFailure,
        )
        try {
            val error = assertFailsWith<MqttException> { client.connect({ _, _ -> }, {}) }
            assertEquals(5, error.connectReturnCode, error.message)
        } finally {
            client.close()
        }
    }

    @Test
    fun aWrongSerialIsRefusedBeforeLoggingIn() {
        fake() ?: return
        val error = assertFailsWith<NetworkException> { openFake(PrinterTlsCheck(null, "22E00FAKE000002")) }
        assertEquals(NetworkException.Kind.TLS, error.kind, error.message)
        assertEquals("This printer’s certificate is for a different serial number. Check the serial number.", describeConnectionFailure(error))
    }

    @Test
    fun aChangedCertificateIsRefused() {
        fake() ?: return
        val error = assertFailsWith<NetworkException> { openFake(PrinterTlsCheck("00".repeat(32), SERIAL)) }
        assertEquals("Printer identity changed. Its certificate is not the one saved when you added it.", describeConnectionFailure(error))
    }

    @Test
    fun aReadThatTimesOutLosesNothing() {
        fake() ?: return
        val connection = openFake(PrinterTlsCheck(null, SERIAL))
        try {
            // The printer says nothing before CONNECT.
            connection.readTimeoutMs = 300
            val timeout = assertFailsWith<NetworkException> { connection.read(ByteArray(16), 0, 16) }
            assertEquals(NetworkException.Kind.TIMEOUT, timeout.kind, timeout.message)
            assertEquals("The printer didn't answer. Is it switched on?", describeConnectionFailure(timeout))
            // The receive that timed out is still waiting; CONNACK must arrive through it.
            connection.write(MqttPackets.connect("orcahandy-ios-test", "bblp", ACCESS_CODE.encodeToByteArray(), 30))
            connection.flush()
            connection.readTimeoutMs = 5_000
            val reader = ConnectionReader(connection)
            assertEquals(0x20, reader.readUnsignedByte())
            assertEquals(2, reader.readUnsignedByte())
            reader.readUnsignedByte()
            assertEquals(0, reader.readUnsignedByte())
        } finally {
            connection.close()
        }
    }

    @Test
    fun closingEndsAWaitingRead() {
        fake() ?: return
        val connection = openFake(PrinterTlsCheck(null, SERIAL))
        runBlocking {
            val reading = async(Dispatchers.Default) { runCatching { connection.read(ByteArray(1), 0, 1) } }
            delay(300)
            connection.close()
            val result = withTimeout(5_000) { reading.await() }
            assertTrue(result.exceptionOrNull() is NetworkException, result.toString())
        }
    }

    private companion object {
        // tools/fake_printer.py's test values, never a real printer's.
        const val SERIAL = "22E00FAKE000001"
        const val ACCESS_CODE = "testcod1"
    }
}
