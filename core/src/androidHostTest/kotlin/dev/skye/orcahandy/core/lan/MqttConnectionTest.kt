package dev.skye.orcahandy.core.lan

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MqttConnectionTest {
    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private fun <T : AutoCloseable> track(value: T): T = value.also { closeables += it }

    private fun plainSocket(port: Int): () -> Socket = { Socket(InetAddress.getLoopbackAddress(), port) }

    private fun connection(
        broker: FakeMqttBroker,
        password: String? = "test-code",
        keepAliveSeconds: Int = 30,
        onClosed: MqttConnection.CloseHandler = MqttConnection.CloseHandler { },
        messages: LinkedBlockingQueue<Pair<String, String>> = LinkedBlockingQueue(),
    ): MqttConnection = track(
        MqttConnection(
            openSocket = plainSocket(broker.port),
            clientId = "orca-mobile-test",
            username = "bblp",
            password = password?.toByteArray(),
            keepAliveSeconds = keepAliveSeconds,
        ),
    ).also { it.connect({ topic, payload -> messages.put(topic to String(payload)) }, onClosed) }

    @Test
    fun connectsSubscribesAndReceivesMessages() {
        val broker = track(FakeMqttBroker(expectedUsername = "bblp", expectedPassword = "test-code"))
        val messages = LinkedBlockingQueue<Pair<String, String>>()
        val mqtt = connection(broker, messages = messages)

        assertEquals(0, mqtt.subscribe("device/SERIAL/report"))
        broker.publishToClient("device/SERIAL/report", """{"print":{"mc_percent":42}}""")

        assertEquals("device/SERIAL/report" to """{"print":{"mc_percent":42}}""", messages.poll(5, TimeUnit.SECONDS))
        assertEquals(listOf("device/SERIAL/report"), broker.subscriptions)
        assertEquals("orca-mobile-test", broker.lastClientId.get())
        assertTrue(mqtt.isConnected)
    }

    @Test
    fun publishesReachTheBroker() {
        val broker = track(FakeMqttBroker())
        val mqtt = connection(broker)

        mqtt.publish("device/SERIAL/request", """{"pushing":{"command":"pushall"}}""".toByteArray())

        val (topic, payload) = checkNotNull(broker.published.poll(5, TimeUnit.SECONDS))
        assertEquals("device/SERIAL/request", topic)
        assertEquals("""{"pushing":{"command":"pushall"}}""", String(payload))
    }

    @Test
    fun qos1PublishesCarryAPacketIdAndTheirPayloadIntact() {
        val broker = track(FakeMqttBroker())
        val mqtt = connection(broker)

        mqtt.publish("device/SERIAL/request", "{\"print\":{\"command\":\"pause\"}}".toByteArray(), qos = 1)
        mqtt.publish("device/SERIAL/request", "{\"print\":{\"command\":\"gcode_line\"}}".toByteArray())

        assertEquals("{\"print\":{\"command\":\"pause\"}}", String(checkNotNull(broker.published.poll(5, TimeUnit.SECONDS)).second))
        assertEquals("{\"print\":{\"command\":\"gcode_line\"}}", String(checkNotNull(broker.published.poll(5, TimeUnit.SECONDS)).second))
        assertEquals(listOf(1, 0), broker.publishedQos.toList())
        // The broker's PUBACK is read and set aside without trouble.
        assertTrue(mqtt.isConnected)
    }

    @Test
    fun aWrongAccessCodeIsReportedPlainlyAndNeverEchoed() {
        val broker = track(FakeMqttBroker(expectedUsername = "bblp", expectedPassword = "right-code"))
        val mqtt = track(MqttConnection(plainSocket(broker.port), "id", "bblp", "wrong-code-123".toByteArray()))

        try {
            mqtt.connect({ _, _ -> }, { })
            fail("expected a refusal")
        } catch (refused: MqttException) {
            assertEquals(4, refused.connectReturnCode)
            assertEquals("Wrong access code.", refused.message)
            assertFalse(generateSequence<Throwable>(refused) { it.cause }.any { it.message?.contains("wrong-code-123") == true })
        }
        assertFalse(mqtt.isConnected)
    }

    @Test
    fun idleConnectionsSendKeepAlivePings() {
        val broker = track(FakeMqttBroker())
        connection(broker, keepAliveSeconds = 1)

        val deadline = System.currentTimeMillis() + 4_000
        while (broker.pings.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue("expected at least one PINGREQ", broker.pings.get() > 0)
    }

    @Test
    fun aDroppedConnectionIsReportedToTheCloseHandler() {
        val broker = track(FakeMqttBroker())
        val closed = CountDownLatch(1)
        val cause = AtomicReference<Throwable?>()
        val mqtt = connection(broker, onClosed = { cause.set(it); closed.countDown() })

        broker.dropClient()

        assertTrue("close handler not called", closed.await(5, TimeUnit.SECONDS))
        assertNotNull(cause.get())
        assertFalse(mqtt.isConnected)
    }

    @Test
    fun closeSaysGoodbyeAndDoesNotCallTheCloseHandler() {
        val broker = track(FakeMqttBroker())
        val closed = CountDownLatch(1)
        val mqtt = connection(broker, onClosed = { closed.countDown() })

        mqtt.close()
        mqtt.close()

        val deadline = System.currentTimeMillis() + 3_000
        while (broker.disconnects.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, broker.disconnects.get())
        assertFalse("close handler must not run on a requested close", closed.await(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun qos1DeliveriesAreAcknowledged() {
        val broker = track(FakeMqttBroker())
        val messages = LinkedBlockingQueue<Pair<String, String>>()
        connection(broker, messages = messages)

        broker.publishToClient("t", "hello".toByteArray(), qos = 1, packetId = 7)

        assertEquals("t" to "hello", messages.poll(5, TimeUnit.SECONDS))
        assertEquals(7, broker.pubacks.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun aRefusedSubscriptionThrows() {
        val broker = track(FakeMqttBroker(deniedTopics = setOf("device/OTHER/report")))
        val mqtt = connection(broker)

        try {
            mqtt.subscribe("device/OTHER/report")
            fail("expected a refusal")
        } catch (refused: MqttException) {
            assertEquals("The printer refused the subscription.", refused.message)
        }
    }

    @Test
    fun aHostThatNeverAnswersFailsFast() {
        val silent = track(ServerSocket(0, 5, InetAddress.getLoopbackAddress()))
        val accepted = mutableListOf<Socket>()
        Thread { runCatching { accepted += silent.accept() } }.apply { isDaemon = true }.start()
        val mqtt = track(MqttConnection(plainSocket(silent.localPort), "id", "bblp", "x".toByteArray(), connectTimeoutMs = 400))

        val started = System.nanoTime()
        try {
            mqtt.connect({ _, _ -> }, { })
            fail("expected a timeout")
        } catch (timeout: MqttException) {
            assertEquals("The printer didn't answer. Is it switched on?", timeout.message)
        }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3_000)
        accepted.forEach { it.close() }
    }

    @Test
    fun anUnreachablePortSaysSo() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort } // now closed
        val mqtt = track(MqttConnection(plainSocket(port), "id", "bblp", "x".toByteArray()))

        try {
            mqtt.connect({ _, _ -> }, { })
            fail("expected a failure")
        } catch (unreachable: MqttException) {
            assertEquals("Could not reach the printer. Check its IP address.", unreachable.message)
        }
    }

    @Test
    fun packetsRoundTripTheVariableLengthHeader() {
        for (size in listOf(0, 1, 127, 128, 16_383, 16_384, 300_000)) {
            val packet = MqttConnection.packet(0x30, ByteArray(size) { 7 })
            val input = java.io.DataInputStream(packet.inputStream())
            assertEquals(0x30, input.readUnsignedByte())
            var length = 0
            var multiplier = 1
            while (true) {
                val digit = input.readUnsignedByte()
                length += (digit and 0x7F) * multiplier
                if (digit and 0x80 == 0) break
                multiplier *= 128
            }
            assertEquals(size, length)
            val body = ByteArray(length).also { input.readFully(it) }
            assertArrayEquals(ByteArray(size) { 7 }, body)
        }
    }
}

/** TLS with certificate pinning, against a throwaway certificate made by keytool at test time. */
class PrinterTlsTest {
    private val dir = Files.createTempDirectory("orca-tls-test").toFile()
    private val serverContext: SSLContext by lazy { serverContext() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun serverContext(): SSLContext {
        val keystore = File(dir, "printer.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "printer", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=TESTSERIAL0001", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", keystore.path, "-storepass", "test-only", "-keypass", "test-only", "-noprompt",
        ).redirectErrorStream(true).start()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed" }
        val store = KeyStore.getInstance("PKCS12").apply { keystore.inputStream().use { load(it, "test-only".toCharArray()) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "test-only".toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
    }

    private fun tlsBroker(): FakeMqttBroker {
        val server = serverContext.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress()) as SSLServerSocket
        return FakeMqttBroker(expectedUsername = "bblp", expectedPassword = "test-code", serverSocket = server)
    }

    @Test
    fun firstUseRecordsTheFingerprintAndLaterConnectionsRequireIt() {
        tlsBroker().use { broker ->
            val seen = AtomicReference<String?>()
            val first = MqttConnection(
                openSocket = { PrinterTls.open("127.0.0.1", broker.port, pinnedSha256 = null, timeoutMs = 5_000) { seen.set(it) } },
                clientId = "id",
                username = "bblp",
                password = "test-code".toByteArray(),
            )
            first.connect({ _, _ -> }, { })
            first.close()
            val fingerprint = checkNotNull(seen.get())
            assertEquals(64, fingerprint.length)

            val pinned = MqttConnection(
                openSocket = { PrinterTls.open("127.0.0.1", broker.port, pinnedSha256 = fingerprint, timeoutMs = 5_000) },
                clientId = "id",
                username = "bblp",
                password = "test-code".toByteArray(),
            )
            pinned.connect({ _, _ -> }, { })
            assertTrue(pinned.isConnected)
            pinned.close()
        }
    }

    @Test
    fun aDifferentCertificateIsRefusedAsAnIdentityChange() {
        tlsBroker().use { broker ->
            val impostorPin = "0".repeat(64)
            val mqtt = MqttConnection(
                openSocket = { PrinterTls.open("127.0.0.1", broker.port, pinnedSha256 = impostorPin, timeoutMs = 5_000) },
                clientId = "id",
                username = "bblp",
                password = "test-code".toByteArray(),
            )
            try {
                mqtt.connect({ _, _ -> }, { })
                fail("expected the pin to reject the certificate")
            } catch (refused: MqttException) {
                assertTrue(refused.message.orEmpty(), refused.message.orEmpty().startsWith(PrinterTls.IDENTITY_CHANGED))
            }
            assertNull("no MQTT CONNECT may be sent to an unverified printer", broker.lastClientId.get())
        }
    }

    @Test
    fun fingerprintsDisplayInGroups() {
        assertEquals("ab12 cd34 ef56", PrinterTls.displayFingerprint("ab12cd34ef56"))
    }
}
