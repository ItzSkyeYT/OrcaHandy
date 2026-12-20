package dev.skye.orcahandy.app.guest

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.TrafficStats
import android.os.Build
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gate G3: the G0/G1 sequence from inside the app's
 * sandbox. Debug builds only. Start it with
 *
 *   adb shell am start -n dev.skye.orcahandy/dev.skye.orcahandy.app.MainActivity --es orca.g3 run
 *
 * The plugin must already be at files/plugin/<name> (default
 * libbambu_networking_02.03.00.62.so; override with --es orca.g3.plugin NAME).
 * Results go to files/g3/result-<time>.json and a one-line summary to logcat
 * (tag OrcaG3). Observation is from outside the guest only: /proc of the
 * child process, the app's own traffic counters and the DNS bridge.
 */
object G3Runner {
    private const val TAG = "OrcaG3"
    private val running = AtomicBoolean(false)

    fun isDebuggable(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    fun launch(context: Context, pluginName: String?) {
        val app = context.applicationContext
        if (!isDebuggable(app) || !running.compareAndSet(false, true)) return
        Thread({
            try {
                val result = run(app, pluginName ?: "libbambu_networking_02.03.00.62.so")
                Log.i(TAG, "G3 ${if (result.optBoolean("passed")) "PASSED" else "FAILED"}: ${summary(result)}")
            } catch (e: Throwable) {
                Log.e(TAG, "G3 crashed", e)
            } finally {
                running.set(false)
            }
        }, "orca-g3").start()
    }

    private fun run(context: Context, pluginName: String): JSONObject {
        val started = System.currentTimeMillis()
        val result = JSONObject()
            .put("gate", "G3")
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", Build.VERSION.RELEASE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("kernel", System.getProperty("os.version"))
            .put("target_sdk", context.applicationInfo.targetSdkVersion)
            .put("selinux_context", readOrNull(File("/proc/self/attr/current"))?.trim('\u0000', '\n', ' '))
            .put("native_library_dir", context.applicationInfo.nativeLibraryDir)
        val steps = JSONArray()
        result.put("steps", steps)
        val out = File(context.filesDir, "g3").apply { mkdirs() }
        val resultFile = File(out, "result-$started.json")
        var ok = true

        val runtime = GuestRuntime(context)
        if (!runtime.isBundled()) {
            return finish(result.put("error", "this build has no emulator (build with -Porcamobile.emulatorDir)"), false, resultFile)
        }
        val plugin = File(context.filesDir, "plugin/$pluginName")
        if (!plugin.isFile) {
            return finish(result.put("error", "no plugin at ${plugin.absolutePath}"), false, resultFile)
        }
        result.put("emulator", runtime.emulator.absolutePath)
            .put("emulator_can_execute", runtime.emulator.canExecute())
        val installStart = System.currentTimeMillis()
        result.put("guest_version", runtime.install()).put("install_ms", System.currentTimeMillis() - installStart)
        val pluginSha = sha256(plugin)
        result.put("plugin", pluginName).put("plugin_sha256", pluginSha)

        val work = File(out, "work-$started")
        val configDir = File(work, "config").apply { mkdirs() }
        val logDir = File(work, "log").apply { mkdirs() }
        val uid = android.os.Process.myUid()
        val rx0 = TrafficStats.getUidRxBytes(uid)
        val tx0 = TrafficStats.getUidTxBytes(uid)

        val events = CopyOnWriteArrayList<JSONObject>()
        val process = try {
            runtime.start()
        } catch (e: Exception) {
            return finish(result.put("error", "could not start the emulator: $e"), false, resultFile)
        }
        val client = PluginHostClient(process, AndroidDns::resolve, onEvent = { events.add(it) })
        var watcher: ProcWatcher? = null

        fun step(name: String, op: String, params: JSONObject = JSONObject(), timeoutMs: Long = 120_000): JSONObject? {
            val t0 = System.currentTimeMillis()
            val reply = try {
                client.request(op, params, timeoutMs)
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.javaClass.simpleName).put("detail", e.message)
            }
            reply.remove("id")
            steps.put(JSONObject(reply.toString()).put("step", name).put("ms", System.currentTimeMillis() - t0))
            if (!reply.optBoolean("ok")) {
                ok = false
                return null
            }
            return reply
        }

        val hello = step("hello", "hello")
        if (hello != null) {
            watcher = ProcWatcher(hello.optInt("pid")).also { it.start() }
        }
        val attempts = JSONArray()
        if (hello != null &&
            step("load", "load", JSONObject().put("plugin_path", plugin.absolutePath)) != null &&
            step(
                "init", "init",
                JSONObject()
                    .put("config_dir", configDir.absolutePath)
                    .put("log_dir", logDir.absolutePath)
                    .put("cert_dir", runtime.certDir.absolutePath)
                    .put("cert_file", "slicer_base64.cer")
                    .put("country_code", "US"),
            ) != null &&
            step("start", "start") != null
        ) {
            val startedAt = System.currentTimeMillis()
            while (true) {
                val reply = step("update_cert", "update_cert")
                val elapsed = System.currentTimeMillis() - startedAt
                attempts.put(JSONObject().put("after_start_ms", elapsed).put("rc", reply?.optInt("rc")))
                if (reply == null || reply.optInt("rc") == 0 || elapsed > 120_000) break
                steps.remove(steps.length() - 1)
                Thread.sleep(1_000)
            }
            Thread.sleep(20_000) // let callbacks and network traffic settle
        }
        result.put("update_cert_attempts", attempts)

        // Every call must have returned 0, not merely replied.
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            if (s.optInt("rc", 0) != 0) ok = false
            val sub = s.optJSONArray("steps") ?: continue
            for (j in 0 until sub.length()) if (sub.getJSONObject(j).optInt("rc", 0) != 0) ok = false
        }

        watcher?.stop()
        result.put("events", JSONArray(events.map { JSONObject(it.toString()) }))
        val exit = client.shutdown()
        result.put("exit_code", exit ?: JSONObject.NULL)
        result.put("dns_queries", JSONArray(client.dnsLog.toList()))
        result.put("host_stderr_lines", client.stderrLines.get())
        watcher?.let {
            result.put("peak_rss_kb", it.peakRssKb)
                .put("max_socket_fds", it.maxSockets)
                .put("child_processes", it.children.size)
        }
        result.put("uid_rx_bytes", TrafficStats.getUidRxBytes(uid) - rx0)
            .put("uid_tx_bytes", TrafficStats.getUidTxBytes(uid) - tx0)
        val unchanged = sha256(plugin) == pluginSha
        result.put("plugin_unchanged", unchanged)
        // Names and sizes only: these folders can hold certificates and state.
        result.put("config_files", listing(configDir)).put("log_files", listing(logDir))
        result.put("total_ms", System.currentTimeMillis() - started)
        return finish(result, ok && unchanged && exit == 0, resultFile)
    }

    private fun finish(result: JSONObject, passed: Boolean, file: File): JSONObject {
        result.put("passed", passed)
        file.writeText(result.toString(2))
        return result
    }

    private fun summary(r: JSONObject): String {
        val load = (0 until (r.optJSONArray("steps")?.length() ?: 0))
            .map { r.getJSONArray("steps").getJSONObject(it) }
            .firstOrNull { it.optString("step") == "load" }
        return "error=${r.optString("error", "-")} version=${load?.optString("version")} " +
            "attempts=${r.optJSONArray("update_cert_attempts")} dns=${r.optJSONArray("dns_queries")?.length()} " +
            "rx=${r.optLong("uid_rx_bytes")} tx=${r.optLong("uid_tx_bytes")} rss_kb=${r.optLong("peak_rss_kb")} " +
            "exit=${r.opt("exit_code")} unchanged=${r.optBoolean("plugin_unchanged")}"
    }

    private fun listing(dir: File): JSONArray =
        JSONArray(dir.walkTopDown().filter { it.isFile }.map { "${it.relativeTo(dir).path} (${it.length()} B)" }.sorted().toList())

    private fun readOrNull(file: File): String? = runCatching { file.readText() }.getOrNull()

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Polls /proc for the emulator process: peak memory, sockets, children. Never attaches to it. */
    private class ProcWatcher(private val pid: Int) {
        @Volatile var peakRssKb = 0L
        @Volatile var maxSockets = 0
        val children = mutableSetOf<Int>()
        @Volatile private var stopped = false
        private val thread = Thread({ loop() }, "orca-g3-proc").apply { isDaemon = true }

        fun start() = thread.start()

        fun stop() {
            stopped = true
            thread.join(2_000)
        }

        private fun loop() {
            while (!stopped && File("/proc/$pid").exists()) {
                runCatching {
                    File("/proc/$pid/status").readLines().firstOrNull { it.startsWith("VmHWM:") }
                        ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.let { peakRssKb = maxOf(peakRssKb, it) }
                }
                runCatching {
                    val sockets = File("/proc/$pid/fd").listFiles()?.count { fd ->
                        runCatching { android.system.Os.readlink(fd.path).startsWith("socket:") }.getOrDefault(false)
                    } ?: 0
                    maxSockets = maxOf(maxSockets, sockets)
                }
                runCatching {
                    File("/proc").listFiles { f -> f.name.all(Char::isDigit) }?.forEach { p ->
                        val stat = runCatching { File(p, "stat").readText() }.getOrNull() ?: return@forEach
                        val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull()
                        if (ppid == pid) synchronized(children) { children.add(p.name.toInt()) }
                    }
                }
                Thread.sleep(200)
            }
        }
    }
}
