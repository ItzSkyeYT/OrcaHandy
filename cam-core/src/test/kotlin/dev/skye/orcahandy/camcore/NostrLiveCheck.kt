package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.Schnorr
import dev.skye.orcahandy.camcore.remote.NostrEvent
import dev.skye.orcahandy.camcore.remote.SignalMessage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Not a test: with NOSTR_LIVE=1 in the environment, a viewer and a Cam meet through the real
 * public relays, each relay on its own, to see which ones accept and pass the signalling events.
 * A throwaway room each run; the messages are sealed. Skipped otherwise.
 */
class NostrLiveCheck {
    @Test
    fun throughTheRealRelays() {
        assumeTrue(System.getenv("NOSTR_LIVE") == "1")
        NostrSignal.DEFAULT_RELAYS.forEach { relay ->
            val secret = "live-check-" + NostrEvent.hex(Schnorr.newSecretKey()).take(16)
            val atCam = LinkedBlockingQueue<SignalMessage>()
            NostrSignal(RemoteRoom(secret), "cam", { atCam.put(it) }, listOf(relay)).use { cam ->
                NostrSignal(RemoteRoom(secret), "viewer", {}, listOf(relay)).use { viewer ->
                    cam.start()
                    viewer.start()
                    val deadline = System.currentTimeMillis() + 8_000
                    while ((cam.connected == 0 || viewer.connected == 0) && System.currentTimeMillis() < deadline) Thread.sleep(100)
                    Thread.sleep(800) // the subscription settles
                    val sent = viewer.send(SignalMessage("hello", "viewer", "live-check-1", System.currentTimeMillis()))
                    val got = atCam.poll(6, TimeUnit.SECONDS)
                    println("LIVE $relay: connected=${cam.connected}/${viewer.connected} sent=$sent received=${got != null}")
                }
            }
        }
    }
}
