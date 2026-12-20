package dev.skye.orcahandy.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnvifDiscoveryTest {
    private val answer = """
        <SOAP-ENV:Envelope xmlns:SOAP-ENV="http://www.w3.org/2003/05/soap-envelope" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery">
        <SOAP-ENV:Body><d:ProbeMatches><d:ProbeMatch>
        <d:Types>dn:NetworkVideoTransmitter tds:Device</d:Types>
        <d:Scopes>onvif://www.onvif.org/type/video_encoder onvif://www.onvif.org/name/Garage%20Cam onvif://www.onvif.org/hardware/IPC-HDW1230S onvif://www.onvif.org/location/</d:Scopes>
        <d:XAddrs>http://[fe80::1]/onvif/device_service http://192.0.2.31/onvif/device_service</d:XAddrs>
        </d:ProbeMatch></d:ProbeMatches></SOAP-ENV:Body></SOAP-ENV:Envelope>
    """.trimIndent()

    @Test
    fun aProbeMatchGivesTheCameraAndItsName() {
        val found = OnvifDiscovery.parse(answer, "192.0.2.99")!!
        assertEquals("192.0.2.31", found.host)
        assertEquals("Garage Cam", found.name)
        assertEquals("IPC-HDW1230S", found.model)
        assertEquals("rtsp://192.0.2.31:554/", found.rtspAddress)
    }

    @Test
    fun otherMessagesAreNotCamerasAndTheSenderIsTheFallback() {
        assertNull(OnvifDiscovery.parse("<Envelope><Hello/></Envelope>", "192.0.2.1"))
        val bare = OnvifDiscovery.parse("<d:ProbeMatch><d:Scopes></d:Scopes></d:ProbeMatch>", "192.0.2.7")!!
        assertEquals("192.0.2.7", bare.host)
        assertNull(bare.name)
    }

    /** The whole round: a pretend camera answers the probe it receives, twice (both probes); one camera found. */
    @Test
    fun aProbeFindsACameraThatAnswers() {
        val camera = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
        val answering = Thread {
            val buffer = ByteArray(8192)
            repeat(2) {
                val asked = java.net.DatagramPacket(buffer, buffer.size)
                runCatching { camera.receive(asked) }.onSuccess {
                    if (String(asked.data, 0, asked.length).contains("NetworkVideoTransmitter")) {
                        val reply = answer.toByteArray()
                        camera.send(java.net.DatagramPacket(reply, reply.size, asked.socketAddress))
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        camera.soTimeout = 3_000
        val found = OnvifDiscovery.probe(waitMs = 1_500, target = java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), camera.localPort))
        answering.join(3_000)
        camera.close()
        assertEquals(listOf(OnvifDiscovery.Found("192.0.2.31", "Garage Cam", "IPC-HDW1230S")), found)
    }

    @Test
    fun theProbeAsksForVideoTransmitters() {
        val probe = OnvifDiscovery.probeMessage("uuid:test")
        assertTrue(probe.contains("dn:NetworkVideoTransmitter") && probe.contains("uuid:test") && probe.contains("/discovery/Probe"))
    }
}
