package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.BridgeSendResult
import dev.skye.orcahandy.core.BridgeTransport
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.EnvelopeKind
import dev.skye.orcahandy.core.FilamentPlanner
import dev.skye.orcahandy.core.FilamentWire
import dev.skye.orcahandy.core.GatewayEnvelope
import dev.skye.orcahandy.core.GatewayEnvelopeDecoder
import dev.skye.orcahandy.core.GatewayProtocolException
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.MOTION_REQUEST_TYPES
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.motionCommandOf
import dev.skye.orcahandy.core.optionBits
import dev.skye.orcahandy.core.motionProblem
import dev.skye.orcahandy.core.validationProblem
import dev.skye.orcahandy.core.render
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bambu Lab printers on the local network, speaking gateway protocol v1 to
 * the app through a [BridgeTransport] like any other backend.
 *
 * One MQTT-over-TLS connection per printer (printers accept few LAN clients).
 * Status is read from `device/<serial>/report`; typed commands are published
 * to `device/<serial>/request`. Reading works in the printer's normal cloud
 * mode with just the access code. Commands need Developer Mode: without it the
 * firmware refuses unsigned commands and shows an error on its screen, so when
 * the report says Developer Mode is off the transport refuses locally instead.
 *
 * All state lives on one engine thread; slow work (connecting) runs on an I/O
 * pool and posts its result back.
 */
class BambuLanTransport(
    initial: List<LanPrinterConfig>,
    private val connector: Connector = Connector.Tls,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timing: Timing = Timing(),
) : BridgeTransport {
    /** Opens (but does not connect) the MQTT connection for one printer. Tests swap in plain sockets. */
    fun interface Connector {
        fun open(config: LanPrinterConfig): MqttConnection

        companion object {
            val Tls = Connector { config ->
                MqttConnection(
                    openSocket = {
                        PrinterTls.open(config.host, MQTT_PORT, config.certificateSha256, CONNECT_TIMEOUT_MS, expectedSerial = config.serial)
                    },
                    clientId = "orca-mobile-" + randomHex(4),
                    username = MQTT_USERNAME,
                    password = config.accessCode.toByteArray(Charsets.UTF_8),
                    keepAliveSeconds = KEEP_ALIVE_SECONDS,
                )
            }
        }
    }

    /** Timings, shortened in tests. */
    data class Timing(
        val reconnectBackoffMs: List<Long> = listOf(5_000, 10_000, 30_000, 60_000, 120_000),
        val afterDropMs: Long = 2_000,
        val authRetryMs: Long = 120_000,
        val heartbeatMs: Long = 10_000,
        val pushallEveryMs: Long = 300_000,
        val commandAckMs: Long = 6_000,
    )

    private class Pending(val request: GatewayEnvelope, val timeout: ScheduledFuture<*>, val sentAt: Long)

    private inner class Session(var config: LanPrinterConfig) {
        var mqtt: MqttConnection? = null
        var connection = ConnectionState.CONNECTING
        var print = JsonValue.Obj(emptyMap())

        /** The print the last `ams_mapping` came with: older firmware sends it once, at a print's start. */
        var amsMapping: BambuReport.MappingOrigin? = null

        /** When the last print start went out (0: never), so a second can't follow while the first is taking. */
        var lastStartAt = 0L
        var hasReport = false
        var productName: String? = null
        var firmware: String? = null
        var lastReportAt = 0L
        var lastPushallAt = 0L
        var failures = 0
        /** The last connect failure's words: a new kind is logged even between the rounds in ten. */
        var lastFailure: String? = null
        var backingOff = false
        var problem: String? = null
        var retry: ScheduledFuture<*>? = null
        var generation = 0
        var lastState: PrinterState? = null

        /** When the current connection attempt began, and whether the reports have gone quiet (both for the log). */
        var connectStartedAt = 0L
        var stale = false
        val news = PrinterNews({ config.name }, { config.serial })
        val pending = LinkedHashMap<String, Pending>()
        // A random start, so a reply to another phone's command (same report topic) is not taken for ours.
        val sequence = AtomicInteger(SEQUENCE_BASE + SecureRandom().nextInt(SEQUENCE_SPREAD))
    }

    @Volatile
    private var listener: BridgeTransport.Listener? = null

    @Volatile
    private var running = false
    private val engine: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "lan-engine").apply { isDaemon = true } }
    private val io: ExecutorService = Executors.newCachedThreadPool { Thread(it, "lan-io").apply { isDaemon = true } }
    private val sessions = LinkedHashMap<String, Session>()
    private val initialConfigs = initial.toList()

    override fun start(listener: BridgeTransport.Listener) {
        this.listener = listener
        running = true
        OrcaLog.i(LogWords.PRINTER, "LAN: starting with ${initialConfigs.size} printer(s)")
        engine.execute { initialConfigs.forEach(::addSession) }
        engine.scheduleWithFixedDelay({ heartbeat() }, timing.heartbeatMs, timing.heartbeatMs, TimeUnit.MILLISECONDS)
    }

    override fun send(messageUtf8: ByteArray): BridgeSendResult {
        if (!running) return BridgeSendResult.NOT_STARTED
        val request = try {
            GatewayEnvelopeDecoder.parseEnvelope(GatewayEnvelopeDecoder.utf8(messageUtf8))
        } catch (error: GatewayProtocolException) {
            OrcaLog.failed(LogWords.PRINTER, "LAN: reading a request from the app", error)
            return BridgeSendResult.FAILED
        }
        if (request.kind != EnvelopeKind.REQUEST || request.requestId == null) {
            OrcaLog.w(LogWords.PRINTER, "LAN: dropped a ${request.kind} ${request.type} that isn't a request with an id")
            return BridgeSendResult.FAILED
        }
        engine.execute { handle(request) }
        return BridgeSendResult.QUEUED
    }

    override fun stop() {
        running = false
        OrcaLog.i(LogWords.PRINTER, "LAN: stopping")
        engine.execute {
            sessions.values.forEach { session ->
                session.retry?.cancel(false)
                session.mqtt?.close()
            }
        }
        engine.shutdown()
        engine.awaitTermination(2, TimeUnit.SECONDS)
        io.shutdownNow()
        listener = null
    }

    /** Adds a printer, or replaces one with the same id and reconnects it. */
    fun addPrinter(config: LanPrinterConfig) = engine.execute {
        val existing = sessions[config.id]
        if (existing == null) addSession(config) else replace(existing, config)
    }

    /** Disconnects and forgets a printer. Refresh the repository afterwards. */
    fun removePrinter(id: String) = engine.execute {
        val session = sessions.remove(id) ?: return@execute
        OrcaLog.i(LogWords.PRINTER, "${who(session)}: removed, disconnecting")
        session.generation++
        session.retry?.cancel(false)
        session.mqtt?.close()
        failPending(session, "The printer was removed.")
    }

    /**
     * For when the phone joins a network or the user pulls to refresh: connected printers are asked for a full report,
     * and printers waiting out the back-off try again at once. Printers waiting on a wrong access code or a changed
     * identity keep waiting for the user.
     */
    fun refreshNow() = engine.execute {
        if (!running) return@execute
        for (session in sessions.values) {
            if (session.connection == ConnectionState.CONNECTED) {
                OrcaLog.i(LogWords.PRINTER, "${who(session)}: refresh, asking for a full report")
                publish(session, PUSHALL)
                session.lastPushallAt = clock()
            } else if (session.backingOff) {
                OrcaLog.i(LogWords.PRINTER, "${who(session)}: refresh, trying again now (was ${session.failures} failure(s) in a row)")
                session.failures = 0
                session.retry?.cancel(false)
                connect(session)
            }
        }
    }

    private fun addSession(config: LanPrinterConfig) {
        val session = Session(config)
        sessions[config.id] = session
        OrcaLog.i(LogWords.PRINTER, "${who(session)}: added (model ${config.model ?: "?"}, ${config.host}, access code ${Redact.presence(config.accessCode)}, pin ${Redact.presence(config.certificateSha256)})")
        emitPrinter(session)
        connect(session)
    }

    private fun replace(session: Session, config: LanPrinterConfig) {
        OrcaLog.i(LogWords.PRINTER, "${who(session)}: settings changed, reconnecting (${config.host}, access code ${Redact.presence(config.accessCode)})")
        session.generation++
        session.retry?.cancel(false)
        session.mqtt?.close()
        session.mqtt = null
        failPending(session, "The printer's settings changed.")
        session.config = config
        session.problem = null
        session.failures = 0
        session.print = JsonValue.Obj(emptyMap())
        session.hasReport = false
        connect(session)
    }

    // ---------------------------------------------------------------- connection lifecycle

    private fun connect(session: Session) {
        if (!running) return
        val generation = ++session.generation
        session.backingOff = false
        session.connection = if (session.failures == 0 && !session.hasReport) ConnectionState.CONNECTING else ConnectionState.RECONNECTING
        emitPrinter(session)
        val config = session.config
        session.connectStartedAt = clock()
        // Still failing (the phone away, the printer off): one round in ten is logged, so the log keeps its history.
        if (loggedRound(session)) OrcaLog.i(LogWords.PRINTER, "${who(session)}: MQTT connecting to ${config.host}:$MQTT_PORT (after ${session.failures} failure(s))")
        io.execute {
            val mqtt = connector.open(config)
            try {
                mqtt.connect(
                    onMessage = { topic, payload -> engine.execute { onMessage(session, generation, topic, payload) } },
                    onClosed = { cause -> engine.execute { onDropped(session, generation, cause) } },
                )
                mqtt.subscribe(reportTopic(config))
                engine.execute { onConnected(session, generation, mqtt) }
            } catch (error: Exception) {
                mqtt.close()
                engine.execute { onConnectFailed(session, generation, error) }
            }
        }
    }

    private fun onConnected(session: Session, generation: Int, mqtt: MqttConnection) {
        if (generation != session.generation || !running) {
            mqtt.close()
            return
        }
        session.mqtt = mqtt
        OrcaLog.i(LogWords.PRINTER, "${who(session)}: MQTT connected in ${clock() - session.connectStartedAt} ms")
        session.connection = ConnectionState.CONNECTED
        session.stale = false
        session.failures = 0
        session.problem = null
        session.print = JsonValue.Obj(emptyMap()) // A fresh connection starts from a full report.
        session.hasReport = false
        publish(session, PUSHALL)
        publish(session, GET_VERSION)
        session.lastPushallAt = clock()
        emitPrinter(session)
    }

    private fun onConnectFailed(session: Session, generation: Int, error: Exception) {
        if (generation != session.generation || !running) return
        val message = (error as? MqttException)?.message ?: MqttConnection.describeIoFailure(error)
        val code = (error as? MqttException)?.connectReturnCode
        val line = "${who(session)}: MQTT connect failed after ${clock() - session.connectStartedAt} ms: \"$message\"" +
            (code?.let { " (CONNACK code $it)" } ?: "") + " [${OrcaLog.describe(error)}]"
        // A warning the first few times; after that it's the phone away from home or the printer off, every two minutes
        // for hours (263 warnings in a day's log, 18 Dec, burying the real ones in Report a problem). A refused access code
        // always warns.
        if (session.failures < WARN_FAILURES || code == 4 || code == 5) OrcaLog.w(LogWords.PRINTER, line)
        else if (session.failures == WARN_FAILURES || loggedRound(session) || message != session.lastFailure) {
            OrcaLog.i(LogWords.PRINTER, line + if (session.failures == WARN_FAILURES) " (still failing: no longer a warning; one round in ten logged, and any new kind of failure)" else "")
        }
        session.lastFailure = message
        when {
            code == 4 || code == 5 -> {
                // Wrong access code: retrying quickly would only hammer the printer.
                fail(session, message, ConnectionState.DISCONNECTED)
                scheduleConnect(session, timing.authRetryMs)
            }
            message.startsWith(PrinterTls.IDENTITY_CHANGED) || message.contains("different serial number") -> {
                // A different machine answers at this address: never retry until the user re-checks it.
                fail(session, message, ConnectionState.DISCONNECTED)
            }
            else -> {
                // Out of reach (switched off, other network): normal, and the printer's card says why.
                // Only problems the user must fix (code, identity) are announced as errors.
                session.failures++
                val state = if (session.failures >= 3) ConnectionState.DISCONNECTED else ConnectionState.RECONNECTING
                val wait = timing.reconnectBackoffMs[(session.failures - 1).coerceAtMost(timing.reconnectBackoffMs.lastIndex)]
                fail(session, message, state, announce = false)
                session.backingOff = true
                scheduleConnect(session, wait)
            }
        }
    }

    private fun onDropped(session: Session, generation: Int, cause: Throwable?) {
        if (generation != session.generation || !running) return
        OrcaLog.w(LogWords.PRINTER, "${who(session)}: MQTT dropped: ${cause?.let { OrcaLog.describe(it) } ?: "no reason given"}")
        session.mqtt = null
        session.stale = false
        failPending(session, "Lost the connection to the printer.")
        session.connection = ConnectionState.RECONNECTING
        emitPrinter(session)
        emitStatus(session)
        session.backingOff = true
        scheduleConnect(session, timing.afterDropMs)
    }

    private fun fail(session: Session, message: String, state: ConnectionState, announce: Boolean = true) {
        val changed = session.problem != message
        session.problem = message
        session.connection = state
        emitPrinter(session)
        emitStatus(session)
        if (announce && changed) {
            emitEvent("gateway_error", errorPayload("printer_unreachable", "${session.config.name}: $message", session.config.id))
        }
    }

    private fun scheduleConnect(session: Session, delayMs: Long) {
        if (loggedRound(session)) OrcaLog.i(LogWords.PRINTER, "${who(session)}: reconnect in ${delayMs / 1000} s (${session.failures} failure(s) in a row)")
        session.retry?.cancel(false)
        session.retry = engine.schedule({ if (sessions[session.config.id] === session) connect(session) }, delayMs, TimeUnit.MILLISECONDS)
    }

    /** Keeps statuses fresh while the connection proves itself alive, and asks for a full report now and then. */
    private fun heartbeat() {
        val now = clock()
        for (session in sessions.values) {
            val mqtt = session.mqtt ?: continue
            if (!mqtt.isConnected) continue
            if (now - session.lastPushallAt >= timing.pushallEveryMs) {
                publish(session, PUSHALL)
                session.lastPushallAt = now
            }
            val quiet = now - maxOf(session.lastReportAt, mqtt.lastActivityMillis)
            if (session.hasReport && quiet > STALE_MS && !session.stale) {
                session.stale = true
                OrcaLog.w(LogWords.PRINTER, "${who(session)}: reports gone stale, nothing heard for ${quiet / 1000} s")
            }
            if (session.hasReport) emitStatus(session)
        }
    }

    // ---------------------------------------------------------------- reports

    private fun onMessage(session: Session, generation: Int, topic: String, payload: ByteArray) {
        if (generation != session.generation || topic != reportTopic(session.config)) return
        val message = runCatching {
            StrictJsonParser.parse(String(payload, Charsets.UTF_8), maxDepth = 64) as? JsonValue.Obj
        }.logFailure(LogWords.PRINTER, "${who(session)}: reading a report (${payload.size} bytes)").getOrNull() ?: return
        (message.fields["print"] as? JsonValue.Obj)?.let { print -> onPrint(session, print) }
        // Light commands live under "system"; their echo comes back there too.
        (message.fields["system"] as? JsonValue.Obj)?.let { system ->
            val sequence = (system.fields["sequence_id"] as? JsonValue.Str)?.value
            if (sequence != null) session.pending[sequence]?.let { acknowledge(session, sequence, it, system) }
        }
        // The camera's settings (video recording) live under "camera"; their echo comes back there too.
        (message.fields["camera"] as? JsonValue.Obj)?.let { camera ->
            val sequence = (camera.fields["sequence_id"] as? JsonValue.Str)?.value
            if (sequence != null) session.pending[sequence]?.let { acknowledge(session, sequence, it, camera) }
        }
        (message.fields["info"] as? JsonValue.Obj)?.let { info -> onInfo(session, info) }
    }

    private fun onPrint(session: Session, print: JsonValue.Obj) {
        val command = (print.fields["command"] as? JsonValue.Str)?.value
        val sequence = (print.fields["sequence_id"] as? JsonValue.Str)?.value
        // A command echo carries result/reason; it is not status.
        if (command != null && command != "push_status") {
            if (sequence != null) session.pending[sequence]?.let { acknowledge(session, sequence, it, print) }
            return
        }
        session.print = BambuReport.merge(session.print, print)
        session.amsMapping = BambuReport.mappingOrigin(session.amsMapping, print, session.print)
        session.hasReport = true
        session.lastReportAt = clock()
        if (session.stale) {
            session.stale = false
            OrcaLog.i(LogWords.PRINTER, "${who(session)}: reports are back")
        }
        val read = BambuReport.read(session.print)
        session.news.observe(session.print, read.alerts, session.amsMapping)
        val state = read.state
        if (state != session.lastState) {
            // A print starting: what the printer says of its start time, raw (none came on 17 Dec: every print got the
            // timelapse id "-0"), and the fields that could name the print instead. Times and ids only, nothing secret.
            if (state == PrinterState.PREPARING || state == PrinterState.PRINTING) {
                val f = session.print.fields
                fun raw(key: String) = f[key]?.let { v -> (v as? JsonValue.Str)?.value ?: (v as? JsonValue.Num)?.literal ?: v.javaClass.simpleName } ?: "absent"
                OrcaLog.i(
                    LogWords.PRINTER,
                    "${who(session)}: a print starts: gcode_start_time=${raw("gcode_start_time")}, task_id=${raw("task_id")}, " +
                        "subtask_id=${raw("subtask_id")}, job_id=${raw("job_id")}, profile_id=${raw("profile_id")}, " +
                        "started as read=${read.jobStartedAtEpochMs ?: "none"}",
                )
            }
            session.lastState = state
            emitPrinter(session)
        }
        emitStatus(session)
    }

    private fun onInfo(session: Session, info: JsonValue.Obj) {
        if ((info.fields["command"] as? JsonValue.Str)?.value != "get_version") return
        val modules = (info.fields["module"] as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
        val ota = modules.firstOrNull { (it.fields["name"] as? JsonValue.Str)?.value == "ota" } ?: return
        session.productName = (ota.fields["product_name"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        session.firmware = (ota.fields["sw_ver"] as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        emitPrinter(session)
    }

    // ---------------------------------------------------------------- requests from the app

    private fun handle(request: GatewayEnvelope) {
        val fields = request.payload.fields
        if (request.type == "list_printers") {
            respond(request, "printers" to JsonValue.Arr(sessions.values.map { summary(it) }))
            return
        }
        val session = sessions[(fields["printer_id"] as? JsonValue.Str)?.value]
            ?: return refuse(request, "That printer is not set up on this phone.")
        when (request.type) {
            "list_files" -> listFiles(session, request)
            "submit_print" -> {
                // A file already on the printer (its file list): print from storage, at QoS 1 like pause and stop.
                val file = (fields["file"] as? JsonValue.Obj)?.fields
                val path = (file?.get("id") as? JsonValue.Str)?.value
                if (path == null || (file["source"] as? JsonValue.Str)?.value != "PRINTER_STORAGE") {
                    return refuse(request, "Only files on the printer can print from here.")
                }
                // Never over a running or paused print: only an idle, finished or failed printer starts one.
                if (!session.hasReport) return refuse(request, "${session.config.name} hasn't reported yet.")
                val state = BambuReport.read(session.print).state
                if (state != PrinterState.IDLE && state != PrinterState.FINISHED && state != PrinterState.FAILED) {
                    return refuse(request, "${session.config.name} is busy.")
                }
                // The printer keeps saying "finished" for a while after a start: one start a minute, whoever asks.
                val now = System.currentTimeMillis()
                if (now - session.lastStartAt < START_GAP_MS) {
                    return refuse(request, "Already starting on ${session.config.name}. Wait a minute.")
                }
                session.lastStartAt = now
                val useAms = (fields["use_ams"] as? JsonValue.Bool)?.value ?: true
                fun array(key: String): JsonValue.Arr =
                    (fields[key] as? JsonValue.Str)?.value?.let { runCatching { StrictJsonParser.parse(it, maxDepth = 4) }.getOrNull() as? JsonValue.Arr }
                        ?: JsonValue.Arr(emptyList())
                fun flag(key: String, fallback: Boolean) = (fields[key] as? JsonValue.Bool)?.value ?: fallback
                val plate = (fields["plate"] as? JsonValue.Num)?.asLongOrNull()?.toInt()?.takeIf { it in 1..64 } ?: 1
                command(
                    session,
                    request,
                    BambuPrint.projectFile(
                        path, useAms, plate, array("ams_mapping"), array("ams_mapping2"),
                        bedLeveling = flag("bed_leveling", true), flowCalibration = flag("flow_cali", false), timelapse = flag("timelapse", false),
                    ),
                    qos = 1,
                )
            }
            // At QoS 1, as Bambu Studio and OrcaSlicer send these three (everything else at QoS 0).
            "pause", "resume", "stop" -> command(session, request, JsonValue.Obj(linkedMapOf("command" to JsonValue.Str(request.type), "param" to JsonValue.Str(""))), qos = 1)
            "set_nozzle_temperature", "set_bed_temperature" -> {
                val celsius = (fields["celsius"] as? JsonValue.Num)?.asLongOrNull() ?: return refuse(request, "Invalid temperature.")
                val gcode = if (request.type == "set_nozzle_temperature") "M104 S$celsius\n" else "M140 S$celsius\n"
                command(session, request, JsonValue.Obj(linkedMapOf("command" to JsonValue.Str("gcode_line"), "param" to JsonValue.Str(gcode))))
            }
            "set_light" -> {
                val on = (fields["on"] as? JsonValue.Bool)?.value ?: return refuse(request, "Light on or off?")
                command(session, request, lightCommand(on), section = "system")
            }
            "set_video_recording" -> {
                val on = (fields["on"] as? JsonValue.Bool)?.value ?: return refuse(request, "Recording on or off?")
                command(session, request, BambuReport.videoRecordingCommand(on), section = "camera")
            }
            "set_fan" -> {
                val fanId = (fields["fan_id"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..255 }?.toInt()
                    ?: return refuse(request, "Which fan?")
                val percent = (fields["percent"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..100 }?.toInt()
                    ?: return refuse(request, "Fan speed must be between 0 and 100 %.")
                command(session, request, BambuReport.fanCommand(fanId, percent, BambuReport.read(session.print).airduct))
            }
            "set_airduct" -> {
                val mode = (fields["mode"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..15 }?.toInt()
                    ?: return refuse(request, "Which mode?")
                command(session, request, BambuReport.airductCommand(mode))
            }
            "set_speed" -> {
                val level = (fields["level"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 1..4 }
                    ?: return refuse(request, "Print speed must be 1 to 4.")
                command(session, request, JsonValue.Obj(linkedMapOf("command" to JsonValue.Str("print_speed"), "param" to JsonValue.Str(level.toString()))))
            }
            in MOTION_REQUEST_TYPES -> motion(session, request)
            else -> filament(session, request) ?: refuse(request, "This printer does not support that yet.")
        }
    }

    /** A filament request: planned from the printer's report, refused in Bambu's words, or sent as Bambu Studio does. Null for other types. */
    private fun filament(session: Session, request: GatewayEnvelope): Unit? {
        val typed = try {
            FilamentWire.command(request)
        } catch (error: GatewayProtocolException) {
            return refuse(request, error.message ?: "That request isn't valid.")
        } ?: return null
        val snapshot = BambuReport.read(session.print)
        // The connection keeps the report current (P1 and A1 send only changes), so its age is the last sign of life.
        val age = clock() - maxOf(session.lastReportAt, session.mqtt?.lastActivityMillis ?: 0L)
        return when (val plan = FilamentPlanner.plan(typed, if (session.hasReport) snapshot.state else PrinterState.UNKNOWN, snapshot.filament, age)) {
            is FilamentPlanner.Plan.Refuse -> {
                if (plan.staleReport && session.mqtt?.isConnected == true) {
                    publish(session, PUSHALL)
                    session.lastPushallAt = clock()
                }
                refuse(request, plan.message)
            }
            is FilamentPlanner.Plan.Send -> command(session, request, BambuFilament.message(plan))
        }
    }

    /**
     * Moving the head, the bed or the extruder, the way Bambu Studio sends it
     * ([BambuMotion]): checked again here against the printer's own report, so
     * nothing moves during a print or before the printer has said what it is doing.
     */
    private fun motion(session: Session, request: GatewayEnvelope) {
        val wanted = motionCommandOf(request, PrinterId(session.config.id)) ?: return refuse(request, "That move doesn't make sense.")
        if (!session.hasReport) return refuse(request, "${session.config.name} hasn't reported yet.")
        val snapshot = BambuReport.read(session.print)
        (wanted.validationProblem() ?: wanted.motionProblem(snapshot.state, snapshot.nozzleCelsius))?.let { return refuse(request, it) }
        val body = when (wanted) {
            is PrinterCommand.Move -> {
                val bedSlinger = BambuMotion.isBedSlinger(session.config.serial, session.productName ?: session.config.model)
                BambuMotion.moveBody(wanted.axis, BambuMotion.printerMillimetres(wanted.axis, wanted.millimetres, bedSlinger), snapshot.motion)
            }
            is PrinterCommand.Home -> BambuMotion.homeBody(snapshot.motion, paused = snapshot.state == PrinterState.PAUSED)
            is PrinterCommand.Extrude -> BambuMotion.extrudeBody(wanted.millimetres, snapshot.motion)
            is PrinterCommand.Calibrate -> {
                if (wanted.motorNoise && !snapshot.motion.motorNoiseCalibration) {
                    return refuse(request, "${session.config.name} has no motor noise calibration.")
                }
                BambuMotion.calibrationBody(wanted.optionBits)
            }
        }
        command(session, request, body)
    }

    private fun command(session: Session, request: GatewayEnvelope, body: JsonValue.Obj, section: String = "print", qos: Int = 0) {
        val mqtt = session.mqtt
        if (mqtt == null || !mqtt.isConnected) return refuse(request, "${session.config.name} is not connected right now.")
        if (BambuReport.read(session.print).developerMode == false) return refuse(request, DEVELOPER_MODE_NOTE)
        val sequence = session.sequence.incrementAndGet().toString()
        val fields = LinkedHashMap(body.fields)
        fields["sequence_id"] = JsonValue.Str(sequence)
        val json = JsonValue.Obj(linkedMapOf(section to JsonValue.Obj(fields))).render()
        if (request.type == "submit_print") {
            // Byte for byte what the printer gets (ams_mapping and ams_mapping2 included), so a refusal can be read against it.
            val path = ((request.payload.fields["file"] as? JsonValue.Obj)?.fields?.get("id") as? JsonValue.Str)?.value
            OrcaLog.i(LogWords.PRINT, "LAN start: ${who(session)}, file \"$path\", QoS $qos, sending exactly: $json")
        } else {
            OrcaLog.i(LogWords.PRINTER, "${who(session)}: sending ${request.type} (sequence_id $sequence, QoS $qos)")
        }
        if (!publish(session, json, qos)) {
            return refuse(request, "Could not send that to the printer.")
        }
        val timeout = engine.schedule({ expire(session, sequence) }, timing.commandAckMs, TimeUnit.MILLISECONDS)
        session.pending[sequence] = Pending(request, timeout, clock())
    }

    /** Bambu's `ledctrl` for the chamber light, as the slicers send it. */
    private fun lightCommand(on: Boolean) = JsonValue.Obj(
        linkedMapOf(
            "command" to JsonValue.Str("ledctrl"),
            "led_node" to JsonValue.Str("chamber_light"),
            "led_mode" to JsonValue.Str(if (on) "on" else "off"),
            "led_on_time" to JsonValue.Num("500"),
            "led_off_time" to JsonValue.Num("500"),
            "loop_times" to JsonValue.Num("0"),
            "interval_time" to JsonValue.Num("0"),
        ),
    )

    private fun acknowledge(session: Session, sequence: String, pending: Pending, echo: JsonValue.Obj) {
        session.pending.remove(sequence)
        pending.timeout.cancel(false)
        val result = (echo.fields["result"] as? JsonValue.Str)?.value?.lowercase(Locale.ROOT)
        val reason = (echo.fields["reason"] as? JsonValue.Str)?.value.orEmpty()
        val took = clock() - pending.sentAt
        val accepted = (result == null || result == "success") && BambuFilament.echoProblem(echo) == null
        val tag = if (pending.request.type == "submit_print") LogWords.PRINT else LogWords.PRINTER
        val answer = "${who(session)}: ${pending.request.type} ${if (accepted) "accepted" else "refused"} by the printer after $took ms: ${echoWords(echo)}"
        if (accepted) OrcaLog.i(tag, answer) else OrcaLog.w(tag, answer)
        BambuFilament.echoProblem(echo)?.let { return refuse(pending.request, it) }
        if (result == null || result == "success") {
            // The printer's own echo: confirmed (a long move goes on only after one).
            respond(
                pending.request,
                "accepted" to JsonValue.Bool(true),
                "message" to JsonValue.Str(doneMessage(pending.request.type)),
                "confirmed" to JsonValue.Bool(true),
            )
        } else {
            refuse(pending.request, if (reason.contains("verify", ignoreCase = true)) DEVELOPER_MODE_NOTE else "The printer refused: ${reason.ifBlank { result }}.")
        }
    }

    /** No echo in time: the command went out, so say so honestly rather than claiming success or failure. */
    private fun expire(session: Session, sequence: String) {
        val pending = session.pending.remove(sequence) ?: return
        OrcaLog.w(
            if (pending.request.type == "submit_print") LogWords.PRINT else LogWords.PRINTER,
            "${who(session)}: ${pending.request.type}: no answer from the printer in ${clock() - pending.sentAt} ms, reporting it as sent",
        )
        respond(pending.request, "accepted" to JsonValue.Bool(true), "message" to JsonValue.Str("Sent to the printer."))
    }

    private fun failPending(session: Session, message: String) {
        session.pending.values.forEach { pending ->
            pending.timeout.cancel(false)
            // A start already sent may have gone through: say so, so nobody sends it again blind.
            refuse(
                pending.request,
                if (pending.request.type == "submit_print") dev.skye.orcahandy.core.START_MAYBE_SENT else message,
            )
        }
        session.pending.clear()
    }

    private fun doneMessage(type: String): String = when (type) {
        "pause" -> "Paused"
        "resume" -> "Resumed"
        "stop" -> "Print stopped"
        "set_nozzle_temperature" -> "Nozzle target set"
        "set_bed_temperature" -> "Bed target set"
        "set_light" -> "Light switched"
        "set_video_recording" -> "Recording set"
        "set_fan" -> "Fan set"
        "set_airduct" -> "Mode set"
        "set_speed" -> "Speed set"
        "move" -> "Moved"
        "home" -> "Homing"
        "extrude" -> "Extruder moved"
        "calibrate" -> "Calibration started"
        else -> "Done"
    }

    // ---------------------------------------------------------------- outgoing envelopes

    private fun publish(session: Session, json: String, qos: Int = 0): Boolean {
        val mqtt = session.mqtt ?: return false
        return try {
            mqtt.publish(requestTopic(session.config), json.toByteArray(Charsets.UTF_8), qos)
            true
        } catch (error: Exception) {
            OrcaLog.failed(LogWords.PRINTER, "${who(session)}: publishing to the printer", error)
            false
        }
    }

    private fun summary(session: Session): JsonValue.Obj = JsonValue.Obj(
        buildMap {
            put("printer_id", JsonValue.Str(session.config.id))
            put("name", JsonValue.Str(session.config.name))
            modelLabel(session)?.let { put("model", JsonValue.Str(it)) }
            session.firmware?.let { put("firmware", JsonValue.Str(it)) }
            put("connection", JsonValue.Str(session.connection.name))
            put("state", JsonValue.Str(if (session.hasReport) BambuReport.read(session.print).state.name else PrinterState.UNKNOWN.name))
        },
    )

    private fun modelLabel(session: Session): String? =
        session.productName ?: session.config.model?.let { "Bambu Lab $it" }

    private fun emitPrinter(session: Session) = emitEvent("printer_changed", summary(session).fields)

    private fun emitStatus(session: Session) {
        if (!session.hasReport) {
            // Nothing heard from the printer yet, so no printer data to report: only that it is
            // not connected, and why (observed now, when the attempt failed).
            val problem = session.problem?.takeIf { session.connection != ConnectionState.CONNECTED } ?: return
            emitEvent(
                "status_changed",
                linkedMapOf(
                    "printer_id" to JsonValue.Str(session.config.id),
                    "connection" to JsonValue.Str(session.connection.name),
                    "state" to JsonValue.Str(PrinterState.UNKNOWN.name),
                    "message" to JsonValue.Str(problem),
                    "observed_at_epoch_ms" to int(clock().coerceAtLeast(0)),
                ),
            )
            return
        }
        val snapshot = BambuReport.read(session.print)
        val observed = maxOf(session.lastReportAt, session.mqtt?.lastActivityMillis ?: 0L)
        val fields = linkedMapOf<String, JsonValue>(
            "printer_id" to JsonValue.Str(session.config.id),
            "connection" to JsonValue.Str(session.connection.name),
            "state" to JsonValue.Str(snapshot.state.name),
        )
        snapshot.jobName?.let { fields["job_name"] = JsonValue.Str(it) }
        snapshot.progressPercent?.let { fields["progress_percent"] = int(it.toLong()) }
        snapshot.layer?.let { fields["layer"] = int(it.toLong()) }
        snapshot.totalLayers?.let { fields["total_layers"] = int(it.toLong()) }
        snapshot.remainingSeconds?.let { fields["remaining_seconds"] = int(it) }
        (session.problem.takeIf { session.connection != ConnectionState.CONNECTED } ?: snapshot.message)?.let { fields["message"] = JsonValue.Str(it) }
        snapshot.nozzleCelsius?.let { fields["nozzle_celsius"] = celsius(it) }
        snapshot.nozzleTargetCelsius?.let { fields["nozzle_target_celsius"] = int(it.toLong()) }
        snapshot.bedCelsius?.let { fields["bed_celsius"] = celsius(it) }
        snapshot.bedTargetCelsius?.let { fields["bed_target_celsius"] = int(it.toLong()) }
        snapshot.lightOn?.let { fields["light_on"] = JsonValue.Bool(it) }
        fields.putAll(BambuReport.cameraFields(snapshot))
        fields.putAll(BambuReport.fanFields(snapshot))
        fields.putAll(BambuReport.motionFields(snapshot))
        fields.putAll(BambuReport.filamentFields(snapshot))
        snapshot.speedLevel?.let { fields["speed_level"] = int(it.toLong()) }
        snapshot.jobStartedAtEpochMs?.let { fields["job_started_at_epoch_ms"] = int(it) }
        snapshot.developerMode?.let { developer ->
            fields["controls_available"] = JsonValue.Bool(developer)
            if (!developer) fields["controls_note"] = JsonValue.Str(DEVELOPER_MODE_NOTE)
        }
        fields["observed_at_epoch_ms"] = int(observed.coerceAtLeast(0))
        emitEvent("status_changed", fields)
    }

    /** What printer [printerId]'s print on now says about its file (#13); null when it isn't here or names none. */
    fun jobFileHints(printerId: String): dev.skye.orcahandy.core.stats.ElsewherePrint.Hints? = runCatching {
        engine.submit<dev.skye.orcahandy.core.stats.ElsewherePrint.Hints?> {
            sessions[printerId]?.takeIf { it.hasReport }?.let { BambuReport.jobFileHints(it.print, amsMapping = it.amsMapping) }
        }.get(5, TimeUnit.SECONDS)
    }.logFailure(LogWords.PRINTER, "LAN: reading the job's file hints").getOrNull()

    /** The names of printer [printerId]'s report fields (Diagnostics, #13); null when it isn't here or hasn't reported. */
    fun reportFields(printerId: String): Set<String>? = runCatching {
        engine.submit<Set<String>?> { sessions[printerId]?.takeIf { it.hasReport }?.print?.fields?.keys?.toSortedSet() }.get(5, TimeUnit.SECONDS)
    }.logFailure(LogWords.PRINTER, "LAN: reading a report's field names").getOrNull()

    /** The models on printer [printerId]'s storage (as its file browser lists them). Blocking; null when it isn't here. */
    fun printerFiles(printerId: String): List<PrinterFile>? {
        val config = runCatching { engine.submit<LanPrinterConfig?> { sessions[printerId]?.config }.get(5, TimeUnit.SECONDS) }
            .logFailure(LogWords.PRINTER, "LAN: looking up a printer for its file list").getOrNull()
            ?: return null
        if (BambuModels.usesJpegCamera(config.serial)) return null
        return channelOf(config).listModels()
    }

    /**
     * #14: the G-code of [plate] in the print file at [path] on printer [printerId] (added by IP, on this network),
     * streamed into [out]. Blocking. The bytes that came, or null when the printer isn't here.
     */
    fun plateGcodeTo(printerId: String, path: String, plate: Int, out: java.io.OutputStream): Long? {
        val config = runCatching { engine.submit<LanPrinterConfig?> { sessions[printerId]?.config }.get(5, TimeUnit.SECONDS) }
            .logFailure(LogWords.PRINTER, "LAN: looking up a printer for a plate's G-code").getOrNull()
            ?: return null
        if (BambuModels.usesJpegCamera(config.serial)) return null
        return channelOf(config).subFileTo(path, "Metadata/plate_$plate.gcode", out)
    }

    /** A file's plates and filaments, with each plate's picture (PNG), for the Start print screen. */
    class FileInfo(val details: PrintFileDetails, val pictures: Map<Int, ByteArray>)

    /**
     * Reads [path]'s plates, filaments and plate pictures from printer [printerId] (one added by IP, on
     * this network), as Bambu Studio's file browser does: two SUB_FILE requests on the file service.
     * Blocking: call it off the main thread. Null when the printer isn't here or the file has no plates.
     */
    fun fileInfo(printerId: String, path: String, withPictures: Boolean = true): FileInfo? {
        val config = runCatching { engine.submit<LanPrinterConfig?> { sessions[printerId]?.config }.get(5, TimeUnit.SECONDS) }
            .logFailure(LogWords.PRINTER, "LAN: looking up a printer for a file's details").getOrNull()
            ?: return null
        if (BambuModels.usesJpegCamera(config.serial)) return null
        fun channel() = channelOf(config)
        val pieces = channel().subFiles(path, listOf(PrintFileDetails.SLICE_INFO, PrintFileDetails.PROJECT_SETTINGS))
        val sliceInfo = pieces[PrintFileDetails.SLICE_INFO] ?: return null
        val details = PrintFileDetails.parse(sliceInfo, pieces[PrintFileDetails.PROJECT_SETTINGS]) ?: return null
        // The pictures are a nicety: the screen works without them.
        if (!withPictures) return FileInfo(details, emptyMap())
        val pictures = runCatching {
            val wanted = details.plates.take(16)
            val got = channel().subFiles(path, wanted.map { it.thumbnailPath })
            wanted.mapNotNull { plate -> got[plate.thumbnailPath]?.let { plate.index to it } }.toMap()
        }.logFailure(LogWords.PRINTER, "LAN: reading the plate pictures of \"$path\"").getOrDefault(emptyMap())
        return FileInfo(details, pictures)
    }

    /** Each printer's way to its files, kept open for a few seconds between questions. */
    private val fileLines = java.util.concurrent.ConcurrentHashMap<String, BambuFileChannel.Line>()

    private fun channelOf(config: LanPrinterConfig) = BambuFileChannel(
        { PrinterTls.open(config.host, BambuFileChannel.PORT, config.certificateSha256, CONNECT_TIMEOUT_MS, expectedSerial = config.serial) },
        config.accessCode,
        fileLines.getOrPut(config.serial) { BambuFileChannel.Line(keepMs = 6_000) },
    )

    /** The file service of printer [printerId] (added by IP, on this network); null when it isn't here or has none. */
    private fun fileChannel(printerId: String): BambuFileChannel? {
        val config = runCatching { engine.submit<LanPrinterConfig?> { sessions[printerId]?.config }.get(5, TimeUnit.SECONDS) }
            .logFailure(LogWords.PRINTER, "LAN: looking up a printer for its file service").getOrNull()
            ?: return null
        if (BambuModels.usesJpegCamera(config.serial)) return null
        return channelOf(config)
    }

    // The Files tab's printer storage. Each is blocking (call it off the main thread), answers null or false
    // when the printer isn't here, and throws the printer's refusal (FileServiceException) or a broken connection.

    /** Deletes the file at [path] (as listed) on printer [printerId]. */
    fun deleteFile(printerId: String, path: String): Boolean {
        val channel = fileChannel(printerId) ?: return false
        channel.deleteFiles(listOf(path))
        return true
    }

    /** Downloads the file at [path] on printer [printerId] into [out]; the bytes that came. Incomplete on a throw. */
    fun downloadFile(printerId: String, path: String, out: java.io.OutputStream): Long? =
        fileChannel(printerId)?.download(path, out)

    /**
     * Uploads [source] to printer [printerId]'s internal storage ("emmc", where Send to Printer puts files) as
     * [name] (a file name, no folder), [onProgress] getting the bytes sent so far. Returns the path it then lists
     * under (a second session lists the models and takes the newest of that name; "/[name]" when it doesn't
     * show), or null when the printer isn't here.
     */
    fun uploadFile(printerId: String, name: String, source: java.io.File, onProgress: (Long) -> Unit = {}): String? {
        require(name.isNotBlank() && '/' !in name) { "a file name, no folder" }
        val channel = fileChannel(printerId) ?: return null
        source.inputStream().buffered().use { input -> channel.upload(name, "emmc", input, source.length(), onProgress) }
        val listed = runCatching { channel.listModels() }.logFailure(LogWords.PRINTER, "LAN: listing the printer's files after the upload of \"$name\"").getOrNull()
        return listed?.firstOrNull { it.name == name }?.path ?: "/$name"
    }

    /** The printer's own timelapse videos on printer [printerId], newest first. */
    fun printerTimelapses(printerId: String): List<PrinterFile>? = fileChannel(printerId)?.listTimelapses()

    /**
     * Pieces of the file at [path] on printer [printerId] (a 3MF's "Metadata/plate_1.png", a timelapse's "thumbnail"),
     * in one SUB_FILE request. Those the file hasn't got are left out; throws when the printer isn't here.
     */
    fun filePieces(printerId: String, path: String, inner: List<String>): Map<String, ByteArray> =
        (fileChannel(printerId) ?: throw FileServiceException("The printer isn't reachable.")).subFiles(path, inner).filterValues { it.isNotEmpty() }

    private fun listFiles(session: Session, request: GatewayEnvelope) {
        val config = session.config
        if (BambuModels.usesJpegCamera(config.serial)) {
            return refuse(request, "Browsing the files on this printer is not available yet.")
        }
        io.execute {
            val listed = runCatching {
                channelOf(config).listModels().let(BambuFileChannel::distinctCopies)
            }.logFailure(LogWords.PRINTER, "LAN: listing ${who(session)}'s files")
            // The transport may have closed meanwhile (printer removed): then nobody waits for the answer.
            runCatching { engine.execute {
                listed.fold(
                    onSuccess = { files ->
                        respond(
                            request,
                            "files" to JsonValue.Arr(
                                files.map { file ->
                                    JsonValue.Obj(
                                        buildMap {
                                            put("id", JsonValue.Str(file.path))
                                            put("name", JsonValue.Str(file.name))
                                            file.sizeBytes?.let { put("size_bytes", JsonValue.Num(it.toString())) }
                                            put("source", JsonValue.Str("PRINTER_STORAGE"))
                                        },
                                    )
                                },
                            ),
                        )
                    },
                    onFailure = { error ->
                        refuse(request, "Couldn't list the printer's files: ${error.message ?: error.javaClass.simpleName}")
                    },
                )
            } }.logFailure(LogWords.PRINTER, "LAN: handing the file list back (the transport had closed?)")
        }
    }

    private fun respond(request: GatewayEnvelope, vararg payload: Pair<String, JsonValue>) =
        deliver("response", request.type, request.requestId, linkedMapOf(*payload))

    private fun refuse(request: GatewayEnvelope, message: String): Unit {
        val printer = sessions[(request.payload.fields["printer_id"] as? JsonValue.Str)?.value]?.let { who(it) } ?: "no such printer"
        OrcaLog.w(if (request.type == "submit_print") LogWords.PRINT else LogWords.PRINTER, "$printer: ${request.type} refused: $message")
        respond(request, "accepted" to JsonValue.Bool(false), "message" to JsonValue.Str(message))
    }

    /** The printer's name and the end of its serial, for log lines. */
    private fun who(session: Session) = "${session.config.name} ${Redact.serial(session.config.serial)}"

    private fun emitEvent(type: String, payload: Map<String, JsonValue>) = deliver("event", type, null, payload)

    private fun deliver(kind: String, type: String, requestId: String?, payload: Map<String, JsonValue>) {
        val envelope = linkedMapOf<String, JsonValue>(
            "version" to JsonValue.Num(GatewayEnvelopeDecoder.SUPPORTED_VERSION.toString()),
            "kind" to JsonValue.Str(kind),
            "type" to JsonValue.Str(type),
        )
        requestId?.let { envelope["request_id"] = JsonValue.Str(it) }
        envelope["payload"] = JsonValue.Obj(payload)
        val target = listener
        if (running && target != null) target.onMessage(JsonValue.Obj(envelope).render().toByteArray(Charsets.UTF_8))
    }

    private fun errorPayload(code: String, message: String, printerId: String? = null) = buildMap {
        put("code", JsonValue.Str(code))
        put("message", JsonValue.Str(message))
        printerId?.let { put("printer_id", JsonValue.Str(it)) }
    }

    /** The first [WARN_FAILURES] connects in a row, then one in ten: what a printer out of reach logs. */
    private fun loggedRound(session: Session): Boolean = session.failures < WARN_FAILURES || session.failures % 10 == 0

    companion object {
        private const val START_GAP_MS = 60_000L

        /** Failed connects in a row logged as warnings; after that, as information (the phone away, or the printer off). */
        private const val WARN_FAILURES = 3

        /** No report and no packet at all for this long: the log says the reports went stale. */
        private const val STALE_MS = 90_000L
        const val MQTT_PORT = 8883
        const val MQTT_USERNAME = "bblp"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val KEEP_ALIVE_SECONDS = 20

        /** Our own sequence range, apart from Bambu Studio's 20000–29999. */
        private const val SEQUENCE_BASE = 30_000
        private const val SEQUENCE_SPREAD = 1_000_000_000

        const val DEVELOPER_MODE_NOTE =
            "Controls need Developer Mode (under LAN Only Mode)."

        private const val PUSHALL = """{"pushing":{"sequence_id":"0","command":"pushall"}}"""
        private const val GET_VERSION = """{"info":{"sequence_id":"0","command":"get_version"}}"""

        fun reportTopic(config: LanPrinterConfig) = "device/${config.serial}/report"

        fun requestTopic(config: LanPrinterConfig) = "device/${config.serial}/request"

        private fun int(value: Long) = JsonValue.Num(value.toString())

        private fun celsius(value: Double) = JsonValue.Num(String.format(Locale.ROOT, "%.1f", value))

        private fun randomHex(bytes: Int): String =
            ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}
