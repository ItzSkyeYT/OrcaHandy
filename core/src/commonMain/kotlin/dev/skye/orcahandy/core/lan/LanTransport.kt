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
import dev.skye.orcahandy.core.PrinterAlert
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.START_MAYBE_SENT
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.epochMillisNow
import dev.skye.orcahandy.core.fixed
import dev.skye.orcahandy.core.hex
import dev.skye.orcahandy.core.log.CodeWords
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.motionCommandOf
import dev.skye.orcahandy.core.motionProblem
import dev.skye.orcahandy.core.net.ByteConnection
import dev.skye.orcahandy.core.net.describeConnectionFailure
import dev.skye.orcahandy.core.optionBits
import dev.skye.orcahandy.core.render
import dev.skye.orcahandy.core.secureRandomBytes
import dev.skye.orcahandy.core.stats.ElsewherePrint
import dev.skye.orcahandy.core.validationProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * BambuLanTransport's shared successor (OrcaHandy on iOS):
 * Bambu Lab printers on the local network, speaking gateway protocol v1 through a [BridgeTransport], with the
 * same behaviour line for line, on coroutines and [MqttClient] instead of executors and MqttConnection, so iOS
 * gets the very status, commands and refusals Android has. Android keeps BambuLanTransport until this one has
 * run against a printer; LanTransportTest runs BambuLanTransportTest's cases against it.
 *
 * One MQTT-over-TLS connection per printer. Status is read from `device/<serial>/report`; typed commands go to
 * `device/<serial>/request`. Commands need Developer Mode; without it the transport refuses locally.
 *
 * All state lives on one serial dispatcher (the "engine"); connecting and the file service run on [ioDispatcher]
 * and post their results back.
 */
class LanTransport(
    initial: List<LanPrinterConfig>,
    private val connector: Connector,
    /** Opens the printer's file service (TLS on [LanFileChannel.PORT]); null where files can't be listed. */
    private val files: FileConnector? = null,
    private val clock: () -> Long = ::epochMillisNow,
    private val timing: Timing = Timing(),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BridgeTransport {
    /** Opens (but does not connect) the MQTT connection for one printer. */
    fun interface Connector {
        fun open(config: LanPrinterConfig): MqttClient

        companion object {
            /** The usual connector: [openTls] makes the TLS connection with the printer's pin and serial checked. */
            fun tls(openTls: (config: LanPrinterConfig, port: Int) -> ByteConnection) = Connector { config ->
                MqttClient(
                    open = { openTls(config, MQTT_PORT) },
                    clientId = "orca-mobile-" + randomHex(4),
                    username = MQTT_USERNAME,
                    password = config.accessCode.encodeToByteArray(),
                    keepAliveSeconds = KEEP_ALIVE_SECONDS,
                    describeFailure = ::describeConnectionFailure,
                )
            }
        }
    }

    /** Opens a connection to the printer's file service. */
    fun interface FileConnector {
        fun open(config: LanPrinterConfig): ByteConnection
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

    private class Pending(val request: GatewayEnvelope, val timeout: Job, val sentAt: Long)

    private inner class Session(var config: LanPrinterConfig) {
        var mqtt: MqttClient? = null
        var connection = ConnectionState.CONNECTING
        var print = JsonValue.Obj(emptyMap())
        var amsMapping: BambuReport.MappingOrigin? = null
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
        var retry: Job? = null
        var generation = 0
        var lastState: PrinterState? = null

        /** When the current connection attempt began, and whether the reports have gone quiet (both for the log). */
        var connectStartedAt = 0L
        var stale = false
        val news = PrinterNews({ config.name }, { config.serial })
        val pending = LinkedHashMap<String, Pending>()

        // A random start, so a reply to another phone's command (same report topic) is not taken for ours.
        var sequence = SEQUENCE_BASE + randomBelow(SEQUENCE_SPREAD)
    }

    @Volatile
    private var listener: BridgeTransport.Listener? = null

    @Volatile
    private var running = false
    private val job = SupervisorJob()
    private val engineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val engine = CoroutineScope(engineDispatcher + job)
    private val io = CoroutineScope(ioDispatcher + job)
    private val sessions = LinkedHashMap<String, Session>()
    private val initialConfigs = initial.toList()

    private fun onEngine(block: () -> Unit) {
        engine.launch { block() }
    }

    private fun schedule(delayMs: Long, block: () -> Unit): Job = engine.launch {
        delay(delayMs)
        block()
    }

    override fun start(listener: BridgeTransport.Listener) {
        this.listener = listener
        running = true
        OrcaLog.i(LogWords.PRINTER, "LAN: starting with ${initialConfigs.size} printer(s)")
        onEngine { initialConfigs.forEach(::addSession) }
        engine.launch {
            while (isActive) {
                delay(timing.heartbeatMs)
                heartbeat()
            }
        }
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
        onEngine { handle(request) }
        return BridgeSendResult.QUEUED
    }

    override fun stop() {
        running = false
        OrcaLog.i(LogWords.PRINTER, "LAN: stopping")
        listener = null
        engine.launch {
            sessions.values.forEach { session ->
                session.retry?.cancel()
                session.mqtt?.close()
            }
        }.invokeOnCompletion { job.cancel() }
    }

    /** Adds a printer, or replaces one with the same id and reconnects it. */
    fun addPrinter(config: LanPrinterConfig) = onEngine {
        val existing = sessions[config.id]
        if (existing == null) addSession(config) else replace(existing, config)
    }

    /** Disconnects and forgets a printer. Refresh the repository afterwards. */
    fun removePrinter(id: String) = onEngine {
        val session = sessions.remove(id) ?: return@onEngine
        OrcaLog.i(LogWords.PRINTER, "${who(session)}: removed, disconnecting")
        session.generation++
        session.retry?.cancel()
        session.mqtt?.close()
        failPending(session, "The printer was removed.")
    }

    /** Connected printers send a full report; printers waiting out the back-off try again at once. */
    fun refreshNow() = onEngine {
        if (!running) return@onEngine
        for (session in sessions.values) {
            if (session.connection == ConnectionState.CONNECTED) {
                OrcaLog.i(LogWords.PRINTER, "${who(session)}: refresh, asking for a full report")
                publish(session, PUSHALL)
                session.lastPushallAt = clock()
            } else if (session.backingOff) {
                OrcaLog.i(LogWords.PRINTER, "${who(session)}: refresh, trying again now (was ${session.failures} failure(s) in a row)")
                session.failures = 0
                session.retry?.cancel()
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
        session.retry?.cancel()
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
        io.launch {
            val mqtt = try {
                connector.open(config)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                onEngine { onConnectFailed(session, generation, error) }
                return@launch
            }
            try {
                mqtt.connect(
                    onMessage = { topic, payload -> onEngine { onMessage(session, generation, topic, payload) } },
                    onClosed = { cause -> onEngine { onDropped(session, generation, cause) } },
                )
                mqtt.subscribe(reportTopic(config))
                onEngine { onConnected(session, generation, mqtt) }
            } catch (error: Exception) {
                mqtt.close()
                if (error is CancellationException) throw error
                onEngine { onConnectFailed(session, generation, error) }
            }
        }
    }

    private fun onConnected(session: Session, generation: Int, mqtt: MqttClient) {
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
        val message = (error as? MqttException)?.message ?: describeConnectionFailure(error)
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
            message.startsWith(PrinterIdentity.IDENTITY_CHANGED) || message.contains("different serial number") -> {
                // A different machine answers at this address: never retry until the user re-checks it.
                fail(session, message, ConnectionState.DISCONNECTED)
            }
            else -> {
                // Out of reach (switched off, other network): normal, and the printer's card says why.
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
        session.retry?.cancel()
        session.retry = schedule(delayMs) { if (sessions[session.config.id] === session) connect(session) }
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
            StrictJsonParser.parse(payload.decodeToString(), maxDepth = 64) as? JsonValue.Obj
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
                val file = (fields["file"] as? JsonValue.Obj)?.fields
                val path = (file?.get("id") as? JsonValue.Str)?.value
                if (path == null || (file["source"] as? JsonValue.Str)?.value != "PRINTER_STORAGE") {
                    return refuse(request, "Only files on the printer can print from here.")
                }
                if (!session.hasReport) return refuse(request, "${session.config.name} hasn't reported yet.")
                val state = BambuReport.read(session.print).state
                if (state != PrinterState.IDLE && state != PrinterState.FINISHED && state != PrinterState.FAILED) {
                    return refuse(request, "${session.config.name} is busy.")
                }
                val now = clock()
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

    private fun filament(session: Session, request: GatewayEnvelope): Unit? {
        val typed = try {
            FilamentWire.command(request)
        } catch (error: GatewayProtocolException) {
            return refuse(request, error.message ?: "That request isn't valid.")
        } ?: return null
        val snapshot = BambuReport.read(session.print)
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
        val sequence = (++session.sequence).toString()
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
        val timeout = schedule(timing.commandAckMs) { expire(session, sequence) }
        session.pending[sequence] = Pending(request, timeout, clock())
    }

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
        pending.timeout.cancel()
        val result = (echo.fields["result"] as? JsonValue.Str)?.value?.lowercase()
        val reason = (echo.fields["reason"] as? JsonValue.Str)?.value.orEmpty()
        val took = clock() - pending.sentAt
        val accepted = (result == null || result == "success") && BambuFilament.echoProblem(echo) == null
        val tag = if (pending.request.type == "submit_print") LogWords.PRINT else LogWords.PRINTER
        val answer = "${who(session)}: ${pending.request.type} ${if (accepted) "accepted" else "refused"} by the printer after $took ms: ${echoWords(echo)}"
        if (accepted) OrcaLog.i(tag, answer) else OrcaLog.w(tag, answer)
        BambuFilament.echoProblem(echo)?.let { return refuse(pending.request, it) }
        if (result == null || result == "success") {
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
            pending.timeout.cancel()
            refuse(pending.request, if (pending.request.type == "submit_print") START_MAYBE_SENT else message)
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
            mqtt.publish(requestTopic(session.config), json.encodeToByteArray(), qos)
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
    suspend fun jobFileHints(printerId: String): ElsewherePrint.Hints? = withContext(engineDispatcher) {
        runCatching { sessions[printerId]?.takeIf { it.hasReport }?.let { BambuReport.jobFileHints(it.print, amsMapping = it.amsMapping) } }
            .logFailure(LogWords.PRINTER, "LAN: reading the job's file hints").getOrNull()
    }

    /** The names of printer [printerId]'s report fields (Diagnostics, #13). */
    suspend fun reportFields(printerId: String): Set<String>? = withContext(engineDispatcher) {
        sessions[printerId]?.takeIf { it.hasReport }?.print?.fields?.keys?.sorted()?.toSet()
    }

    private suspend fun configOf(printerId: String): LanPrinterConfig? = withContext(engineDispatcher) { sessions[printerId]?.config }

    private fun channel(config: LanPrinterConfig): LanFileChannel? {
        val opener = files ?: return null
        if (BambuModels.usesJpegCamera(config.serial)) return null
        return LanFileChannel({ opener.open(config) }, config.accessCode)
    }

    /** The models on printer [printerId]'s storage. Null when it isn't here or has no file service. */
    suspend fun printerFiles(printerId: String): List<PrinterFile>? {
        val config = configOf(printerId) ?: return null
        val channel = channel(config) ?: return null
        return withContext(io.coroutineContext) { channel.listModels() }
    }

    /** #14: the G-code of [plate] in [path], streamed to [sink] as it comes. The bytes that came, or null. */
    suspend fun plateGcodeTo(printerId: String, path: String, plate: Int, sink: (ByteArray) -> Unit): Long? {
        val config = configOf(printerId) ?: return null
        val channel = channel(config) ?: return null
        return withContext(io.coroutineContext) { channel.subFileTo(path, "Metadata/plate_$plate.gcode", sink) }
    }

    /** A file's plates and filaments, with each plate's picture (PNG), for the Start print screen. */
    class FileInfo(val details: PrintFileDetails, val pictures: Map<Int, ByteArray>)

    /** Reads [path]'s plates, filaments and pictures from printer [printerId], as Bambu Studio's file browser does. */
    suspend fun fileInfo(printerId: String, path: String, withPictures: Boolean = true): FileInfo? {
        val config = configOf(printerId) ?: return null
        if (channel(config) == null) return null
        return withContext(io.coroutineContext) {
            val pieces = channel(config)!!.subFiles(path, listOf(PrintFileDetails.SLICE_INFO, PrintFileDetails.PROJECT_SETTINGS))
            val sliceInfo = pieces[PrintFileDetails.SLICE_INFO] ?: return@withContext null
            val details = PrintFileDetails.parse(sliceInfo, pieces[PrintFileDetails.PROJECT_SETTINGS]) ?: return@withContext null
            if (!withPictures) return@withContext FileInfo(details, emptyMap())
            val pictures = runCatching {
                val wanted = details.plates.take(16)
                val got = channel(config)!!.subFiles(path, wanted.map { it.thumbnailPath })
                wanted.mapNotNull { plate -> got[plate.thumbnailPath]?.let { plate.index to it } }.toMap()
            }.logFailure(LogWords.PRINTER, "LAN: reading the plate pictures of \"$path\"").getOrDefault(emptyMap())
            FileInfo(details, pictures)
        }
    }

    private fun listFiles(session: Session, request: GatewayEnvelope) {
        val config = session.config
        if (BambuModels.usesJpegCamera(config.serial)) {
            return refuse(request, "Browsing the files on this printer is not available yet.")
        }
        val channel = channel(config) ?: return refuse(request, "Browsing the printer's files is not available here yet.")
        io.launch {
            val listed = runCatching { channel.listModels().let(LanFileChannel::distinctCopies) }
                .logFailure(LogWords.PRINTER, "LAN: listing ${who(session)}'s files")
            onEngine {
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
                        refuse(request, "Couldn't list the printer's files: ${error.message ?: error::class.simpleName}")
                    },
                )
            }
        }
    }

    private fun respond(request: GatewayEnvelope, vararg payload: Pair<String, JsonValue>) =
        deliver("response", request.type, request.requestId, linkedMapOf(*payload))

    private fun refuse(request: GatewayEnvelope, message: String) {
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
        if (running && target != null) target.onMessage(JsonValue.Obj(envelope).render().encodeToByteArray())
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

        private fun celsius(value: Double) = JsonValue.Num(value.fixed(1))

        internal fun randomHex(bytes: Int): String = secureRandomBytes(bytes).joinToString("") { it.hex(2) }

        /** A secure random number in 0 until [bound]. */
        private fun randomBelow(bound: Int): Int {
            val b = secureRandomBytes(4)
            val n = ((b[0].toInt() and 0x7F) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
            return n % bound
        }
    }
}

/**
 * What a printer's reports change, said in the log once per change and never once per report: the gcode state and
 * stage, `print_error` (with Bambu's words), the HMS list (new codes and cleared ones) and where the AMS mapping came
 * from. One per printer session; shared by the transports that merge reports (LAN and Bambu Cloud).
 */
internal class PrinterNews(private val name: () -> String, private val serial: () -> String) {
    private var started = false
    private var gcode: String? = null
    private var stage: Long? = null
    private var error = 0L
    private var codes: Map<String, PrinterAlert>? = null
    private var origin: BambuReport.MappingOrigin? = null

    /** [print] is the merged `print` object; [alerts] and [mappingOrigin] come from the same report. */
    fun observe(print: JsonValue.Obj, alerts: List<PrinterAlert>?, mappingOrigin: BambuReport.MappingOrigin?) {
        try {
            val serial = serial()
            val who = "${name()} ${Redact.serial(serial)}"
            val nowGcode = (print.fields["gcode_state"] as? JsonValue.Str)?.value?.uppercase()
            val nowStage = numberOf(print.fields["stg_cur"])
            val nowError = numberOf(print.fields["print_error"]) ?: 0L
            val first = !started
            started = true
            if (first) {
                OrcaLog.i(LogWords.PRINTER, "$who: first report: gcode_state ${nowGcode ?: "?"}, stage ${stageText(nowStage)}")
            } else if (nowGcode != gcode || nowStage != stage) {
                val parts = mutableListOf<String>()
                if (nowGcode != gcode) parts += "gcode_state ${gcode ?: "?"} -> ${nowGcode ?: "?"}"
                if (nowStage != stage) parts += "stage ${stageText(stage)} -> ${stageText(nowStage)}"
                OrcaLog.i(LogWords.PRINTER, "$who: ${parts.joinToString(", ")}")
            }
            if (nowError != error) {
                val context = "gcode_state ${nowGcode ?: "?"}, stage ${stageText(nowStage)}"
                if (nowError != 0L) {
                    OrcaLog.w(LogWords.PRINTER, "$who: ${CodeWords.describePrintError(serial, nowError)} ($context)")
                } else {
                    OrcaLog.i(LogWords.PRINTER, "$who: print_error cleared, was ${CodeWords.printErrorCode(error)} ($context)")
                }
            }
            gcode = nowGcode
            stage = nowStage
            error = nowError
            if (alerts != null) {
                val before = codes.orEmpty()
                val now = alerts.associateBy { it.code }
                for (alert in alerts) {
                    if (alert.code !in before) OrcaLog.w(LogWords.PRINTER, "$who: " + LogWords.alert(alert, CodeWords.alert(serial, alert)))
                }
                val gone = before.keys.filter { it !in now }
                if (gone.isNotEmpty()) OrcaLog.i(LogWords.PRINTER, "$who: HMS cleared: ${gone.joinToString(", ")}")
                codes = now
            }
            if (mappingOrigin != origin) {
                origin = mappingOrigin
                if (mappingOrigin != null) {
                    OrcaLog.i(
                        LogWords.PRINTER,
                        "$who: ams_mapping came with job \"${mappingOrigin.job ?: "?"}\", started ${mappingOrigin.startTime ?: "(not known yet)"}",
                    )
                }
            }
        } catch (error: Exception) {
            OrcaLog.failed(LogWords.PRINTER, "reading what a report changed", error)
        }
    }

    private fun stageText(stage: Long?): String =
        if (stage == null) "?" else stage.toString() + (BambuReport.stageName(stage.toInt())?.let { " ($it)" } ?: "")

    private fun numberOf(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> value.asLongOrNull() ?: value.literal.toDoubleOrNull()?.toLong()
        is JsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }
}

/** The words of a command's echo as the printer sent them: `result`, `reason`, `err_code` and the like, for the log. */
internal fun echoWords(echo: JsonValue.Obj): String {
    val parts = listOf("command", "result", "reason", "err_code", "error_code", "errno", "message")
        .mapNotNull { key -> echo.fields[key]?.let { "$key=${it.render()}" } }
    return if (parts.isEmpty()) "no result or reason in it" else parts.joinToString(", ")
}
