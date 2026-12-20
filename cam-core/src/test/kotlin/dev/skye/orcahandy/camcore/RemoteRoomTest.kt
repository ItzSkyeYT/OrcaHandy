package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.Json
import dev.skye.orcahandy.camcore.remote.NostrEvent
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.Schnorr
import dev.skye.orcahandy.camcore.remote.SignalMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRoomTest {
    @Test
    fun jsonRoundTripsAndEscapesLikeNip01() {
        val value = mapOf("a" to listOf(1L, "two\n\"3\"", true, null), "b" to mapOf("c" to 2.5))
        val text = Json.write(value)
        assertEquals("""{"a":[1,"two\n\"3\"",true,null],"b":{"c":2.5}}""", text)
        assertEquals(mapOf("a" to listOf(1.0, "two\n\"3\"", true, null), "b" to mapOf("c" to 2.5)), Json.parse(text))
        assertEquals("é \u0001", Json.parse("\"\\u00e9 \\u0001\""))
    }

    @Test
    fun eventsAreSignedAndTamperingShows() {
        val key = Schnorr.newSecretKey()
        val event = NostrEvent.create(key, NostrEvent.SIGNAL_KIND, listOf(listOf("t", "room")), "hello", createdAt = 1_765_000_000)
        assertTrue(event.isValid())
        val back = NostrEvent.fromMap(Json.parse(event.toJson()) as Map<*, *>)!!
        assertEquals(event, back)
        assertTrue(back.isValid())
        assertFalse(event.copy(content = "hullo").isValid())
        assertFalse(event.copy(tags = listOf(listOf("t", "other"))).isValid())
    }

    @Test
    fun onlyThePairedSecretOpensTheRoom() {
        val room = RemoteRoom("pair-1234-ABCD-wxyz")
        val same = RemoteRoom("pair-1234-ABCD-wxyz")
        val other = RemoteRoom("pair-1234-ABCD-wxyZ")
        assertEquals(room.tag, same.tag)
        assertNotEquals(room.tag, other.tag)
        assertEquals(32, room.tag.length)
        assertFalse("the tag doesn't carry the secret", room.tag.contains("pair"))
        val sealed = room.seal("""{"type":"hello"}""")
        assertNotEquals(room.seal("""{"type":"hello"}"""), sealed)
        assertEquals("""{"type":"hello"}""", same.open(sealed))
        assertNull(other.open(sealed))
        val tampered = sealed.toCharArray().also { it[20] = if (it[20] == 'A') 'B' else 'A' }.concatToString()
        assertNull(room.open(tampered))
        assertNull(room.open("not base64 at all"))
    }

    @Test
    fun signalMessagesRoundTripAndRefuseNonsense() {
        val offer = SignalMessage("offer", "viewer", "session-1234", 1_765_000_000_000, sdp = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\n")
        assertEquals(offer, SignalMessage.decode(offer.encode()))
        val ice = SignalMessage("ice", "cam", "session-1234", 1, candidate = "candidate:1 1 udp 2122260223 192.0.2.7 50000 typ host", sdpMid = "0", sdpMLineIndex = 0)
        assertEquals(ice, SignalMessage.decode(ice.encode()))
        assertNull(SignalMessage.decode("""{"type":"pwn","from":"cam","session":"session-1234","sent_at":1}"""))
        assertNull(SignalMessage.decode("""{"type":"hello","from":"someone","session":"session-1234","sent_at":1}"""))
        assertNull(SignalMessage.decode("""{"type":"hello","from":"cam","session":"x","sent_at":1}"""))
        assertNull(SignalMessage.decode("nope"))
    }
}
