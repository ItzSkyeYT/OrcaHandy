package dev.skye.orcahandy.camcore

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamPeersTest {
    private fun ip(text: String) = InetAddress.getByName(text)

    @Test
    fun homeNetworksTailscaleAndThePhoneItself() {
        listOf("127.0.0.1", "::1", "192.168.1.20", "10.0.0.5", "172.16.3.4", "169.254.1.1", "100.64.0.1", "100.127.255.254",
            "fe80::1", "fd7a:115c:a1e0::1", "fc00::5", "::ffff:192.168.1.20")
            .forEach { assertTrue(it, CamPeers.allowed(ip(it))) }
    }

    @Test
    fun theInternetIsTurnedAway() {
        listOf("8.8.8.8", "100.128.0.1", "100.63.255.255", "172.32.0.1", "2001:4860:4860::8888", "2a01:cb00::1", "::ffff:8.8.8.8")
            .forEach { assertFalse(it, CamPeers.allowed(ip(it))) }
        assertFalse(CamPeers.allowed(null))
    }

    @Test
    fun nothingComesInOverMobileData() {
        listOf("rmnet_data0", "rmnet0", "v4-rmnet_data2", "ccmni1", "seth_lte0", "wwan0", "r_rmnet_data0")
            .forEach { assertTrue(it, CamPeers.mobileData(it)) }
        listOf("wlan0", "eth0", "tun0", "lo", "swlan0", "p2p0")
            .forEach { assertFalse(it, CamPeers.mobileData(it)) }
        // Through the phone itself, judged by the peer as before.
        assertTrue(CamPeers.allowed(ip("127.0.0.1"), ip("127.0.0.1")))
        assertFalse(CamPeers.allowed(ip("8.8.8.8"), ip("127.0.0.1")))
    }
}
