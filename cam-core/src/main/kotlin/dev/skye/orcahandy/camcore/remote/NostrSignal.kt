package dev.skye.orcahandy.camcore.remote

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** One relay connection: what the pool needs, so tests can stand in a fake relay. */
interface RelayLink : Closeable {
    fun send(text: String): Boolean
}

/** Opens [RelayLink]s; [onOpen], [onText] and [onClosed] report back. */
fun interface RelayDialer {
    fun dial(url: String, onOpen: () -> Unit, onText: (String) -> Unit, onClosed: () -> Unit): RelayLink
}

/** The real thing: OkHttp WebSockets. */
class OkHttpRelayDialer(private val client: OkHttpClient = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()) : RelayDialer {
    override fun dial(url: String, onOpen: () -> Unit, onText: (String) -> Unit, onClosed: () -> Unit): RelayLink {
        val socket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = onOpen()
                override fun onMessage(webSocket: WebSocket, text: String) = onText(text)
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = onClosed()
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = onClosed()
            },
        )
        return object : RelayLink {
            override fun send(text: String) = socket.send(text)
            override fun close() {
                socket.close(1000, null)
            }
        }
    }
}

/**
 * OrcaHandy and Cam talking through public Nostr relays (no self-hosting needed): several
 * relays at once so no single one matters, each message sealed by the [room] and signed with a
 * throwaway key. Messages from this side ([role]), from another room, unsealable, stale (older
 * than [MAX_AGE_MS]) or already seen through another relay are dropped. Lost relays are dialled
 * again with a growing pause.
 */
class NostrSignal(
    private val room: RemoteRoom,
    private val role: String,
    private val onMessage: (SignalMessage) -> Unit,
    private val relays: List<String> = DEFAULT_RELAYS,
    private val dialer: RelayDialer = OkHttpRelayDialer(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Closeable {
    private val key = Schnorr.newSecretKey()
    private val links = ConcurrentHashMap<String, RelayLink>()
    private val open = ConcurrentHashMap.newKeySet<String>()
    private val failures = ConcurrentHashMap<String, Int>()
    private val seen = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 512
    }
    private val subscription = "orcahandy-" + NostrEvent.hex(Schnorr.newSecretKey()).take(12)
    private val closed = AtomicBoolean(false)
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "nostr-signal").apply { isDaemon = true } }

    /** Relays connected now. */
    val connected: Int get() = open.size

    fun start() {
        relays.forEach(::dial)
    }

    private val subscribed = ConcurrentHashMap.newKeySet<String>()

    /**
     * What was sent in the last [OUTBOX_MS], given to each relay as it opens: on mobile data the
     * relays take a second or two, and before 8 Dec what was sent meanwhile (the first offer, every
     * ICE candidate) was dropped, so a link away from home often never formed. Receivers drop the
     * copies that come through several relays.
     */
    private val outbox = ArrayDeque<Pair<Long, String>>()
    private val flushed = ConcurrentHashMap.newKeySet<String>()

    private fun flush(url: String) {
        val link = links[url] ?: return
        if (url !in open || !flushed.add(url)) return
        val recent = synchronized(outbox) {
            val now = clock()
            outbox.filter { now - it.first <= OUTBOX_MS }.map { it.second }
        }
        recent.forEach { link.send(it) }
    }

    /** Subscribes on [url] once it is both open and known, whichever comes last. */
    private fun subscribe(url: String) {
        val link = links[url] ?: return
        if (url !in open || !subscribed.add(url)) return
        val since = clock() / 1000 - 30
        link.send(Json.write(listOf("REQ", subscription, mapOf("kinds" to listOf(NostrEvent.SIGNAL_KIND), "#t" to listOf(room.tag), "since" to since))))
    }

    private fun dial(url: String) {
        if (closed.get()) return
        subscribed -= url
        links[url] = dialer.dial(
            url,
            onOpen = {
                open += url
                failures[url] = 0
                subscribe(url)
                flush(url)
            },
            onText = ::onText,
            onClosed = {
                open -= url
                subscribed -= url
                flushed -= url
                links.remove(url)
                if (!closed.get()) {
                    val tries = (failures[url] ?: 0) + 1
                    failures[url] = tries
                    timer.schedule({ dial(url) }, minOf(60_000L, 1_000L shl minOf(tries, 6)), TimeUnit.MILLISECONDS)
                }
            },
        )
        subscribe(url)
        flush(url)
    }

    private fun onText(text: String) {
        val frame = runCatching { Json.parse(text) as List<*> }.getOrNull() ?: return
        if (frame.firstOrNull() != "EVENT" || frame.size < 3) return
        val event = NostrEvent.fromMap(frame[2] as? Map<*, *> ?: return) ?: return
        if (event.kind != NostrEvent.SIGNAL_KIND || event.tags.none { it.size >= 2 && it[0] == "t" && it[1] == room.tag }) return
        synchronized(seen) {
            if (seen.containsKey(event.id)) return
            seen[event.id] = true
        }
        // Our side's own messages come back from every relay (and to this app's other links in the same room):
        // dropped before the signature check, the costly part (pure-Kotlin Schnorr).
        if (sentBy(event.id) == role) return
        if (!event.isValid()) return
        val message = room.open(event.content)?.let(SignalMessage::decode) ?: return
        if (message.from == role) return
        if (kotlin.math.abs(clock() - message.sentAt) > MAX_AGE_MS) return
        onMessage(message)
    }

    /** Sends [message] through every relay connected now, and each that opens within a minute; false when none is open now. */
    fun send(message: SignalMessage): Boolean {
        val event = NostrEvent.create(key, NostrEvent.SIGNAL_KIND, listOf(listOf("t", room.tag)), room.seal(message.encode()))
        rememberOwn(event.id, role)
        val frame = Json.write(listOf("EVENT", Json.parse(event.toJson())))
        synchronized(outbox) {
            val now = clock()
            outbox.addLast(now to frame)
            while (outbox.size > OUTBOX_MAX || (outbox.isNotEmpty() && now - outbox.first().first > OUTBOX_MS)) outbox.removeFirst()
        }
        var any = false
        open.forEach { url -> if (links[url]?.send(frame) == true) any = true }
        return any
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        links.values.forEach { link ->
            runCatching { link.send(Json.write(listOf("CLOSE", subscription))) }
            runCatching { link.close() }
        }
        links.clear()
        open.clear()
        timer.shutdownNow()
    }

    companion object {
        /**
         * The ids of events this process sent lately, through any link, with the side that sent them: a link
         * drops its own side's (it would after opening them anyway), never the other side's (a Cam and a
         * viewer in one process, as in the tests).
         */
        private val own = object : LinkedHashMap<String, String>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 2_048
        }

        private fun rememberOwn(id: String, role: String) = synchronized(own) { own[id] = role }

        private fun sentBy(id: String): String? = synchronized(own) { own[id] }

        /** Messages older than this are not believed (replays). */
        const val MAX_AGE_MS = 120_000L
        private const val OUTBOX_MS = 60_000L
        private const val OUTBOX_MAX = 64

        /** Large public relays run by different people; any one of them is enough. */
        val DEFAULT_RELAYS = listOf(
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net",
            "wss://nostr.mom",
            "wss://offchain.pub",
        )
    }
}
