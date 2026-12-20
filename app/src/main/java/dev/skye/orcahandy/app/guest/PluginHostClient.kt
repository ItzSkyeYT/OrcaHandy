package dev.skye.orcahandy.app.guest

import dev.skye.orcahandy.core.guest.PluginHostFrames
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Speaks plugin-host's protocol (v0) with a running plugin-host. Answers
 * `dns_query` events itself through [resolver]; other events go to [onEvent].
 * [onExit] runs once, on the reader thread, when the host's output ends.
 */
class PluginHostClient(
    private val process: Process,
    private val resolver: (String) -> AndroidDns.Answer,
    private val onEvent: (JSONObject) -> Unit,
    private val onExit: () -> Unit = {},
    /** Camera samples (media frames), on the reader thread. Keep it quick. */
    private val onMedia: (PluginHostFrames.Frame.Media) -> Unit = {},
) : Closeable {
    private val output = BufferedOutputStream(process.outputStream)
    private val writeLock = Any()
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, LinkedBlockingQueue<JSONObject>>()
    private val asyncIds = ConcurrentHashMap.newKeySet<Long>()
    private val dnsPool = Executors.newFixedThreadPool(4)

    /** Names asked for and what came back (no addresses). */
    val dnsLog = CopyOnWriteArrayList<JSONObject>()
    val stderrLines = AtomicInteger(0)
    /**
     * The emulator's own last word ("qemu: uncaught target signal 11 ..."), the one stderr line kept:
     * the plugin's own output can hold account details and is only counted.
     */
    @Volatile private var emulatorLine: String? = null

    /** Media frames that failed in [onMedia]: the first and then every 300th is logged, not one per picture. */
    private val mediaFailures = AtomicInteger(0)

    init {
        OrcaLog.i(TAG, "plugin-host: process started, reading its frames")
        Thread({ readFrames() }, "plugin-host-reader").apply { isDaemon = true }.start()
        Thread({
            process.errorStream.bufferedReader().forEachLine { line ->
                stderrLines.incrementAndGet()
                if (line.startsWith("qemu: ")) emulatorLine = line.take(160)
            }
        }, "plugin-host-stderr").apply { isDaemon = true }.start()
    }

    fun request(op: String, params: JSONObject = JSONObject(), timeoutMs: Long = 120_000): JSONObject {
        if (!process.isAlive) return JSONObject().put("ok", false).put("error", "host_exited")
        val id = nextId.getAndIncrement()
        val slot = LinkedBlockingQueue<JSONObject>(1)
        pending[id] = slot
        try {
            send(JSONObject(params.toString()).put("id", id).put("op", op))
        } catch (error: java.io.IOException) {
            OrcaLog.w(TAG, "plugin-host: \"$op\" couldn't be written, the host has gone (${OrcaLog.describe(error)})")
            pending.remove(id)
            return JSONObject().put("ok", false).put("error", "host_exited")
        }
        val reply = slot.poll(timeoutMs, TimeUnit.MILLISECONDS)
        pending.remove(id)
        if (reply == null) OrcaLog.w(TAG, "plugin-host: \"$op\" got no reply within $timeoutMs ms")
        return reply ?: throw TimeoutException("$op: no reply within $timeoutMs ms")
    }

    private fun send(frame: JSONObject) {
        synchronized(writeLock) {
            PluginHostFrames.write(output, frame.toString().toByteArray(Charsets.UTF_8))
        }
    }

    private fun readFrames() {
        val input = BufferedInputStream(process.inputStream)
        try {
            while (true) {
                val next = PluginHostFrames.readAny(input) ?: break
                if (next is PluginHostFrames.Frame.Media) {
                    runCatching { onMedia(next) }.onFailure {
                        val count = mediaFailures.incrementAndGet()
                        if (count == 1 || count % 300 == 0) OrcaLog.failed(TAG, "handling a camera picture from plugin-host ($count failed so far)", it)
                    }
                    continue
                }
                val frame = JSONObject(String((next as PluginHostFrames.Frame.Message).json, Charsets.UTF_8))
                when {
                    frame.optString("event") == "dns_query" -> dnsPool.execute { answer(frame) }
                    frame.has("event") -> onEvent(frame)
                    else -> {
                        val id = frame.optLong("id", -1)
                        if (asyncIds.remove(id)) {
                            if (!frame.optBoolean("ok")) {
                                dnsLog.add(JSONObject().put("answer_error", frame.optString("error")))
                            }
                        } else {
                            pending[id]?.offer(frame)
                        }
                    }
                }
            }
        } catch (error: Exception) {
            // The host exited or sent garbage; pending requests fail below.
            OrcaLog.w(TAG, "plugin-host: reading its frames ended: ${OrcaLog.describe(error)}")
        }
        val gone = JSONObject().put("ok", false).put("error", "host_exited")
        pending.values.forEach { it.offer(gone) }
        // How it ended, for crashes in Bambu's library (one was gone 37 ms after a camera start).
        runCatching {
            val code = if (process.waitFor(2, TimeUnit.SECONDS)) process.exitValue().toString() else "still running"
            Thread.sleep(100) // the emulator's last line may still be on its way
            // Exit 0 is the host closed on purpose (the app in the background, the account signed out): no warning.
            val clean = code == "0"
            android.util.Log.println(if (clean) android.util.Log.INFO else android.util.Log.WARN, "OrcaCloud", "plugin-host ended: exit $code${emulatorLine?.let { ", $it" } ?: ""}")
            val line = "plugin-host: process ended, exit $code, ${stderrLines.get()} stderr line(s)${emulatorLine?.let { ", $it" } ?: ""}"
            if (clean) OrcaLog.i(TAG, line) else OrcaLog.w(TAG, line)
        }.logFailure(TAG, "plugin-host: reading how it ended")
        runCatching { onExit() }.logFailure(TAG, "plugin-host: handling its exit")
    }

    private fun answer(query: JSONObject) {
        val name = query.optString("name")
        val answer = resolver(name)
        OrcaLog.i(TAG, "plugin-host: DNS $name -> ${answer.status} (${answer.addresses.size} address(es))")
        dnsLog.add(JSONObject().put("name", name).put("status", answer.status).put("addresses", answer.addresses.size))
        val id = nextId.getAndIncrement()
        asyncIds.add(id)
        runCatching {
            send(
                JSONObject()
                    .put("id", id)
                    .put("op", "dns_answer")
                    .put("query_id", query.get("query_id"))
                    .put("status", answer.status)
                    .put("addresses", JSONArray(answer.addresses)),
            )
        }.logFailure(TAG, "plugin-host: sending the DNS answer for $name")
    }

    /** Asks plugin-host to exit and returns its exit code (or null if it had to be killed). */
    fun shutdown(timeoutMs: Long = 20_000): Int? {
        runCatching { request("shutdown", timeoutMs = timeoutMs) }.logFailure(TAG, "plugin-host: asking it to shut down")
        val exited = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!exited) {
            OrcaLog.w(TAG, "plugin-host: didn't exit within $timeoutMs ms, killed")
            process.destroyForcibly()
        }
        dnsPool.shutdownNow()
        OrcaLog.i(TAG, "plugin-host: shut down, exit ${if (exited) process.exitValue().toString() else "none (killed)"}")
        return if (exited) process.exitValue() else null
    }

    override fun close() {
        shutdown()
    }

    private companion object {
        const val TAG = "OrcaGuest"
    }
}
