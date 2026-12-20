package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.Json
import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RelayDialer
import dev.skye.orcahandy.camcore.remote.RelayLink
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.SignalMessage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A relay in memory: it stores nothing and passes each EVENT to every subscription whose "#t" matches. */
class FakeRelay : RelayDialer {
    private class Client(val onText: (String) -> Unit) {
        val subs = CopyOnWriteArrayList<Pair<String, List<String>>>()
    }

    private val clients = CopyOnWriteArrayList<Client>()
    val events = CopyOnWriteArrayList<String>()

    override fun dial(url: String, onOpen: () -> Unit, onText: (String) -> Unit, onClosed: () -> Unit): RelayLink {
        val client = Client(onText)
        clients += client
        val link = object : RelayLink {
            override fun send(text: String): Boolean {
                val frame = Json.parse(text) as List<*>
                when (frame[0]) {
                    "REQ" -> {
                        @Suppress("UNCHECKED_CAST")
                        val tags = (frame[2] as Map<String, Any?>)["#t"] as List<String>
                        client.subs += (frame[1] as String) to tags
                    }
                    "EVENT" -> {
                        events += text
                        val event = frame[1] as Map<*, *>
                        val tag = (event["tags"] as List<*>).map { it as List<*> }.firstOrNull { it[0] == "t" }?.get(1)
                        clients.forEach { other ->
                            other.subs.filter { tag in it.second }.forEach { (sub, _) -> other.onText(Json.write(listOf("EVENT", sub, event))) }
                        }
                    }
                }
                return true
            }

            override fun close() {
                clients -= client
            }
        }
        onOpen()
        return link
    }
}

/** A relay that opens only when told to, like one still connecting over mobile data. */
class SlowRelay(private val inner: FakeRelay) : RelayDialer {
    private val waiting = CopyOnWriteArrayList<() -> Unit>()

    override fun dial(url: String, onOpen: () -> Unit, onText: (String) -> Unit, onClosed: () -> Unit): RelayLink =
        inner.dial(url, onOpen = { waiting += onOpen }, onText = onText, onClosed = onClosed)

    fun openAll() {
        val now = waiting.toList()
        waiting.clear()
        now.forEach { it() }
    }
}

class NostrSignalTest {
    /**
     * 8 Dec, away from home: on mobile data the relays took a second or two to open, and what was
     * sent before (the first offer, every ICE candidate) was dropped, so the link never formed.
     */
    @Test
    fun whatIsSentBeforeARelayOpensGoesOutWhenItDoes() {
        val relay = FakeRelay()
        val slow = SlowRelay(relay)
        val atCam = LinkedBlockingQueue<SignalMessage>()
        val urls = listOf("wss://a.example.test", "wss://b.example.test")
        NostrSignal(RemoteRoom(secret), "cam", { atCam.put(it) }, urls, relay).use { cam ->
            NostrSignal(RemoteRoom(secret), "viewer", {}, urls, slow).use { viewer ->
                cam.start()
                viewer.start()
                assertEquals(0, viewer.connected)
                val now = System.currentTimeMillis()
                val offer = SignalMessage("offer", "viewer", "session-1", now, sdp = "v=0")
                val ice = SignalMessage("ice", "viewer", "session-1", now, candidate = "candidate:1 1 udp 1 192.0.2.1 5000 typ host", sdpMid = "0", sdpMLineIndex = 0)
                viewer.send(offer)
                viewer.send(ice)
                assertNull(atCam.poll(200, TimeUnit.MILLISECONDS))
                slow.openAll()
                assertEquals(offer, atCam.poll(2, TimeUnit.SECONDS))
                assertEquals(ice, atCam.poll(2, TimeUnit.SECONDS))
                assertNull("each once, though both relays carried them", atCam.poll(300, TimeUnit.MILLISECONDS))
            }
        }
    }

    private val secret = "pair-1234-ABCD-wxyz"

    @Test
    fun viewerAndCamMeetThroughTheRelaysOnce() {
        val relay = FakeRelay()
        val atCam = LinkedBlockingQueue<SignalMessage>()
        val atViewer = LinkedBlockingQueue<SignalMessage>()
        // Two relay addresses, both the same fake: each message arrives twice and must be passed on once.
        val urls = listOf("wss://a.example.test", "wss://b.example.test")
        NostrSignal(RemoteRoom(secret), "cam", { atCam.put(it) }, urls, relay).use { cam ->
            NostrSignal(RemoteRoom(secret), "viewer", { atViewer.put(it) }, urls, relay).use { viewer ->
                cam.start()
                viewer.start()
                assertEquals(2, viewer.connected)
                val offer = SignalMessage("offer", "viewer", "session-1234", System.currentTimeMillis(), sdp = "v=0")
                assertTrue(viewer.send(offer))
                assertEquals(offer, atCam.poll(2, TimeUnit.SECONDS))
                assertNull("passed on once, and never back to its sender", atCam.poll(300, TimeUnit.MILLISECONDS) ?: atViewer.poll(10, TimeUnit.MILLISECONDS))
                val answer = SignalMessage("answer", "cam", "session-1234", System.currentTimeMillis(), sdp = "v=0 answer")
                cam.send(answer)
                assertEquals(answer, atViewer.poll(2, TimeUnit.SECONDS))
                // The relay only ever saw sealed content.
                assertTrue(relay.events.none { it.contains("v=0") || it.contains(secret) })
            }
        }
    }

    @Test
    fun anotherRoomAndStaleMessagesAreIgnored() {
        val relay = FakeRelay()
        val atCam = LinkedBlockingQueue<SignalMessage>()
        val urls = listOf("wss://a.example.test")
        NostrSignal(RemoteRoom(secret), "cam", { atCam.put(it) }, urls, relay).use { cam ->
            NostrSignal(RemoteRoom("another-pairing-secret"), "viewer", {}, urls, relay).use { stranger ->
                NostrSignal(RemoteRoom(secret), "viewer", {}, urls, relay).use { old ->
                    cam.start()
                    stranger.start()
                    old.start()
                    stranger.send(SignalMessage("hello", "viewer", "session-9999", System.currentTimeMillis()))
                    old.send(SignalMessage("hello", "viewer", "session-1111", System.currentTimeMillis() - 10 * 60_000))
                    assertNull(atCam.poll(500, TimeUnit.MILLISECONDS))
                }
            }
        }
    }
}
