package dev.skye.orcahandy.core.cloud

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
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.lan.PrinterNews
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.lan.BambuMotion
import dev.skye.orcahandy.core.lan.BambuReport
import dev.skye.orcahandy.core.motionCommandOf
import dev.skye.orcahandy.core.motionProblem
import dev.skye.orcahandy.core.validationProblem
import dev.skye.orcahandy.core.render
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The printers on the signed-in Bambu account, speaking gateway protocol v1
 * to the app through a [BridgeTransport] like every other backend.
 *
 * Status comes from the plugin's cloud MQTT reports; commands are signed by
 * the plugin, so they work with the printer in cloud mode and Developer Mode
 * off. [excludedSerials] are left out: the printers the user hid on this
 * phone. Printers also set up on the local network stay in; the app's
 * [SignedControlRouter] keeps their copy here out of sight and lets it stand
 * in when the local network can't reach them.
 *
 * All state lives on one engine thread.
 */
class CloudTransport(
    private val plugin: CloudPlugin,
    private val excludedSerials: () -> Set<String>,
    private val clock: () -> Long = System::currentTimeMillis,
    // Under the bridge's 10 s, above the plugin side's two tries (about 7.5 s).
    private val commandTimeoutMs: Long = 9_000,
    private val heartbeatMs: Long = 10_000,
) : BridgeTransport {
    private val engine = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "orca-cloud").apply { isDaemon = true }
    }

    @Volatile
    private var listener: BridgeTransport.Listener? = null

    @Volatile
    private var running = false
    private var subscription: AutoCloseable? = null

    // Engine thread only.
    private val reports = HashMap<String, JsonValue.Obj>()
    private val lastReportAt = HashMap<String, Long>()

    // For the log (engine thread only): what each printer's reports changed, the names, who is quiet, the account as last said.
    private val news = HashMap<String, PrinterNews>()
    private val names = HashMap<String, String>()
    private val quiet = HashSet<String>()
    private val online = HashMap<String, Boolean>()
    private var lastSignedIn: Boolean? = null

    override fun start(listener: BridgeTransport.Listener) {
        this.listener = listener
        running = true
        OrcaLog.i(LogWords.PRINTER, "cloud: starting (signed in ${plugin.signedIn})")
        subscription = plugin.addListener(object : CloudPlugin.Listener {
            override fun onAccountChanged() {
                post { announce() }
            }

            override fun onReport(serial: String, reportJson: String) {
                post { this@CloudTransport.onReport(serial, reportJson) }
            }
        })
        post { announce() }
        runCatching { engine.scheduleWithFixedDelay({ heartbeat() }, heartbeatMs, heartbeatMs, TimeUnit.MILLISECONDS) }
            .logFailure(LogWords.PRINTER, "cloud: scheduling the heartbeat")
    }

    override fun send(messageUtf8: ByteArray): BridgeSendResult {
        if (!running) return BridgeSendResult.NOT_STARTED
        val request = try {
            GatewayEnvelopeDecoder.parseEnvelope(GatewayEnvelopeDecoder.utf8(messageUtf8))
        } catch (error: GatewayProtocolException) {
            OrcaLog.failed(LogWords.PRINTER, "cloud: reading a request from the app", error)
            return BridgeSendResult.FAILED
        }
        if (request.kind != EnvelopeKind.REQUEST || request.requestId == null) {
            OrcaLog.w(LogWords.PRINTER, "cloud: dropped a ${request.kind} ${request.type} that isn't a request with an id")
            return BridgeSendResult.FAILED
        }
        post { handle(request) }
        return BridgeSendResult.QUEUED
    }

    override fun stop() {
        running = false
        OrcaLog.i(LogWords.PRINTER, "cloud: stopping")
        subscription?.close()
        engine.shutdown()
        engine.awaitTermination(2, TimeUnit.SECONDS)
    }

    /** Re-announces the printers, for example after a printer was added to or removed from the local network. */
    fun refresh() = post { announce() }

    private fun post(task: () -> Unit) {
        if (!engine.isShutdown) runCatching { engine.execute(task) }.logFailure(LogWords.PRINTER, "cloud: queueing work on the engine")
    }

    // ---------------------------------------------------------------- account and reports

    private fun visible(): List<CloudPrinter> {
        if (!plugin.signedIn) return emptyList()
        val excluded = excludedSerials()
        return plugin.printers().filter { it.serial !in excluded }
    }

    private fun announce() {
        emitEvent("auth_changed", mapOf("state" to JsonValue.Str(if (plugin.signedIn) "SIGNED_IN" else "SIGNED_OUT")))
        val printers = visible()
        val serials = printers.map { it.serial }.toSet()
        if (lastSignedIn != plugin.signedIn) {
            OrcaLog.i(LogWords.PRINTER, "cloud: account ${if (plugin.signedIn) "signed in" else "signed out"}")
            lastSignedIn = plugin.signedIn
        }
        val before = names.keys.toSet()
        for (printer in printers) {
            if (printer.serial !in before) {
                OrcaLog.i(LogWords.PRINTER, "cloud: printer on the account: ${printer.name} ${Redact.serial(printer.serial)}, model ${printer.model ?: "?"}, ${if (printer.online) "online" else "offline"}")
            }
            if (online[printer.serial] != null && online[printer.serial] != printer.online) {
                OrcaLog.i(LogWords.PRINTER, "cloud: ${printer.name} ${Redact.serial(printer.serial)} is now ${if (printer.online) "online" else "offline"}")
            }
            names[printer.serial] = printer.name
            online[printer.serial] = printer.online
        }
        (before - serials).forEach { gone ->
            OrcaLog.i(LogWords.PRINTER, "cloud: printer left the list: ${names[gone] ?: "?"} ${Redact.serial(gone)}")
            names.remove(gone)
            online.remove(gone)
            news.remove(gone)
            quiet.remove(gone)
        }
        reports.keys.retainAll(serials)
        lastReportAt.keys.retainAll(serials)
        printers.forEach { printer ->
            emitEvent("printer_changed", summary(printer).fields)
            emitStatus(printer)
        }
    }

    /**
     * For checking what a printer's firmware says (debug tools, #13): the names of its merged report's fields
     * and the print-file hints read from it. Null when no report has come.
     */
    fun reportHints(printerId: String): Pair<Set<String>, dev.skye.orcahandy.core.stats.ElsewherePrint.Hints?>? {
        val report = runCatching { serialOf(printerId)?.let { reports[it] } }.logFailure(LogWords.PRINTER, "cloud: reading a printer's report for the hints").getOrNull() ?: return null
        return report.fields.keys.toSortedSet() to BambuReport.jobFileHints(report)
    }

    private fun onReport(serial: String, reportJson: String) {
        val update = runCatching { StrictJsonParser.parse(reportJson, MAX_DEPTH) }
            .logFailure(LogWords.PRINTER, "cloud: reading a report of ${Redact.serial(serial)} (${reportJson.length} chars)").getOrNull() as? JsonValue.Obj ?: return
        val printer = visible().firstOrNull { it.serial == serial } ?: return
        val before = reports[serial]
        reports[serial] = before?.let { BambuReport.merge(it, update) } ?: update
        lastReportAt[serial] = clock()
        if (quiet.remove(serial)) OrcaLog.i(LogWords.PRINTER, "cloud: ${printer.name} ${Redact.serial(serial)}: reports are back")
        names[serial] = printer.name
        news.getOrPut(serial) { PrinterNews({ "${names[serial] ?: "Bambu Cloud printer"} (cloud)" }, { serial }) }
            .observe(reports.getValue(serial), BambuReport.read(reports.getValue(serial)).alerts, null)
        if (before == null || BambuReport.read(before).state != BambuReport.read(reports.getValue(serial)).state) {
            emitEvent("printer_changed", summary(printer).fields)
        }
        emitStatus(printer)
    }

    /**
     * Like the local-network backend: while a printer keeps reporting, no news
     * means no change, so its last status is re-sent as current. A printer
     * that went quiet keeps its old time and shows as stale.
     */
    private fun heartbeat() {
        if (!running) return
        visible().forEach { printer ->
            if (isLive(printer.serial)) {
                emitStatus(printer)
            } else if (lastReportAt[printer.serial] != null && quiet.add(printer.serial)) {
                OrcaLog.w(LogWords.PRINTER, "cloud: ${printer.name} ${Redact.serial(printer.serial)}: reports gone stale, none for ${(clock() - (lastReportAt[printer.serial] ?: 0L)) / 1000} s")
            }
        }
    }

    private fun isLive(serial: String): Boolean =
        lastReportAt[serial]?.let { clock() - it < LIVE_REPORT_MS } == true

    // ---------------------------------------------------------------- requests from the app

    private fun handle(request: GatewayEnvelope) {
        val fields = request.payload.fields
        if (request.type == "list_printers") {
            respond(request, "printers" to JsonValue.Arr(visible().map { summary(it) }))
            return
        }
        val id = (fields["printer_id"] as? JsonValue.Str)?.value
        val printer = visible().firstOrNull { printerId(it.serial) == id }
            ?: return refuse(request, "That printer is not on your Bambu account.")
        when (request.type) {
            "pause", "resume", "stop" -> command(printer, request, CloudCommand(request.type))
            "set_nozzle_temperature", "set_bed_temperature" -> {
                val celsius = (fields["celsius"] as? JsonValue.Num)?.asLongOrNull() ?: return refuse(request, "Invalid temperature.")
                command(printer, request, CloudCommand(request.type, celsius.toInt()))
            }
            "set_light" -> {
                val on = (fields["on"] as? JsonValue.Bool)?.value ?: return refuse(request, "Light on or off?")
                command(printer, request, CloudCommand("set_light", on = on))
            }
            "set_video_recording" -> {
                val on = (fields["on"] as? JsonValue.Bool)?.value ?: return refuse(request, "Recording on or off?")
                command(printer, request, CloudCommand("set_video_recording", on = on))
            }
            "set_fan" -> {
                val fanId = (fields["fan_id"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..255 }
                    ?: return refuse(request, "Which fan?")
                val percent = (fields["percent"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..100 }
                    ?: return refuse(request, "Fan speed must be between 0 and 100 %.")
                val airduct = reports[printer.serial]?.let { BambuReport.read(it).airduct } ?: false
                command(printer, request, CloudCommand("set_fan", fanId = fanId.toInt(), percent = percent.toInt(), airduct = airduct))
            }
            "set_airduct" -> {
                val mode = (fields["mode"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 0..15 }
                    ?: return refuse(request, "Which mode?")
                command(printer, request, CloudCommand("set_airduct", mode = mode.toInt()))
            }
            "set_speed" -> {
                val level = (fields["level"] as? JsonValue.Num)?.asLongOrNull()?.takeIf { it in 1..4 }
                    ?: return refuse(request, "Print speed must be 1 to 4.")
                command(printer, request, CloudCommand("set_speed", level = level.toInt()))
            }
            in MOTION_REQUEST_TYPES -> motion(printer, request)
            "list_files" -> listFiles(printer, request)
            "submit_print" -> refuse(request, "Starting a print over Bambu Cloud is not available yet.")
            else -> filament(printer, request) ?: refuse(request, "This printer does not support that yet.")
        }
    }

    /**
     * The printer's files away from home, through Bambu's tunnel (as Bambu Studio browses a printer it can't reach on
     * the home network): the same list, in the same shape, as there. Opening the tunnel takes a while (Bambu's address,
     * then the printer), so it's done off the engine's thread and the answer goes back on it.
     */
    private fun listFiles(printer: CloudPrinter, request: GatewayEnvelope) {
        Thread({
            val listed = runCatching {
                plugin.withPrinterFiles(printer.serial) { channel -> dev.skye.orcahandy.core.lan.BambuFileFrames.distinctCopies(channel.listModels()) }
            }
            runCatching {
                engine.execute {
                    listed.fold(
                        onSuccess = { files ->
                            if (files == null) {
                                refuse(request, plugin.printerFilesWhy(printer.serial) ?: "Can't reach the printer's files right now.")
                            } else {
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
                            }
                        },
                        onFailure = { error -> refuse(request, "Couldn't list the printer's files: ${error.message ?: error.javaClass.simpleName}") },
                    )
                }
            }.logFailure(LogWords.PRINTER, "cloud: handing the file list back (the transport had closed?)")
        }, "orca-cloud-files").apply { isDaemon = true }.start()
    }

    /** A filament request: planned from the printer's last report (as on the local network), then signed by the plugin. Null for other types. */
    private fun filament(printer: CloudPrinter, request: GatewayEnvelope): Unit? {
        val typed = try {
            FilamentWire.command(request)
        } catch (error: GatewayProtocolException) {
            return refuse(request, error.message ?: "That request isn't valid.")
        } ?: return null
        val snapshot = reports[printer.serial]?.let(BambuReport::read)
        // A report counts as current for 5 minutes here; a load or unload wants one at most 30 s old.
        val age = lastReportAt[printer.serial]?.let { clock() - it }
        return when (val plan = FilamentPlanner.plan(typed, snapshot?.state ?: PrinterState.UNKNOWN, snapshot?.filament, age)) {
            is FilamentPlanner.Plan.Refuse -> {
                if (plan.staleReport) plugin.requestReport(printer.serial)
                refuse(request, plan.message)
            }
            is FilamentPlanner.Plan.Send -> command(printer, request, CloudCommand(plan.type, filament = plan.params))
        }
    }

    /**
     * Moving the head, the bed or the extruder: checked against the printer's last
     * report (nothing moves during a print, or before it has reported), then signed
     * by the plugin, which sends it once.
     */
    private fun motion(printer: CloudPrinter, request: GatewayEnvelope) {
        val wanted = motionCommandOf(request, PrinterId(printerId(printer.serial)))
            ?: return refuse(request, "That move doesn't make sense.")
        val report = reports[printer.serial] ?: return refuse(request, "${printer.name} hasn't reported yet.")
        val snapshot = BambuReport.read(report)
        (wanted.validationProblem() ?: wanted.motionProblem(snapshot.state, snapshot.nozzleCelsius))?.let { return refuse(request, it) }
        command(printer, request, wanted.toCloudCommand(bedSlinger = BambuMotion.isBedSlinger(printer.serial, printer.model)))
    }

    private fun command(printer: CloudPrinter, request: GatewayEnvelope, command: CloudCommand) {
        if (connection(printer) != ConnectionState.CONNECTED) return refuse(request, "${printer.name} is offline.")
        val answered = AtomicBoolean(false)
        val sentAt = clock()
        OrcaLog.i(LogWords.PRINTER, "cloud: ${printer.name} ${Redact.serial(printer.serial)}: sending ${command.type} through the plugin")
        plugin.sendCommand(printer.serial, command) { result ->
            post {
                if (answered.compareAndSet(false, true)) {
                    val line = "cloud: ${printer.name} ${Redact.serial(printer.serial)}: ${command.type} ${if (result.accepted) "accepted" else "refused"}, confirmed ${result.confirmed}, ${clock() - sentAt} ms, \"${result.message}\""
                    if (result.accepted) OrcaLog.i(LogWords.PRINTER, line) else OrcaLog.w(LogWords.PRINTER, line)
                    respond(
                        request,
                        "accepted" to JsonValue.Bool(result.accepted),
                        "message" to JsonValue.Str(result.message),
                        "confirmed" to JsonValue.Bool(result.accepted && result.confirmed),
                    )
                }
            }
        }
        engine.schedule({
            // No answer in time: the command went out, so say so honestly.
            if (answered.compareAndSet(false, true)) {
                OrcaLog.w(LogWords.PRINTER, "cloud: ${printer.name} ${Redact.serial(printer.serial)}: ${command.type}: no answer in ${clock() - sentAt} ms, reporting it as sent")
                respond(request, "accepted" to JsonValue.Bool(true), "message" to JsonValue.Str("Sent to the printer."))
            }
        }, commandTimeoutMs, TimeUnit.MILLISECONDS)
    }

    // ---------------------------------------------------------------- outgoing envelopes

    /**
     * Online when Bambu Cloud's list says so, or when the printer itself spoke in the last two minutes (the list
     * lags behind). Not "it ever reported": that kept a printer switched off overnight "connected" and "Finished",
     * its camera retrying through the cloud for nothing.
     */
    private fun connection(printer: CloudPrinter): ConnectionState {
        val heard = lastReportAt[printer.serial]
        val recently = heard != null && clock() - heard < QUIET_MS
        return if (printer.online || recently) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED
    }

    private fun offMessage(printer: CloudPrinter) = "${printer.name.trim()} isn't answering. Switched off?"

    private fun summary(printer: CloudPrinter): JsonValue.Obj = JsonValue.Obj(
        buildMap {
            put("printer_id", JsonValue.Str(printerId(printer.serial)))
            put("name", JsonValue.Str(printer.name))
            printer.model?.takeIf { it.isNotBlank() }?.let { model ->
                put("model", JsonValue.Str(if (model.startsWith("Bambu Lab", ignoreCase = true)) model else "Bambu Lab $model"))
            }
            put("connection", JsonValue.Str(connection(printer).name))
            printer.firmware?.takeIf { it.isNotBlank() }?.let { put("firmware", JsonValue.Str(it)) }
            val state = reports[printer.serial]?.let { BambuReport.read(it).state } ?: PrinterState.UNKNOWN
            put("state", JsonValue.Str(state.name))
        },
    )

    private fun emitStatus(printer: CloudPrinter) {
        val report = reports[printer.serial]
        val connection = connection(printer)
        val fields = linkedMapOf<String, JsonValue>(
            "printer_id" to JsonValue.Str(printerId(printer.serial)),
            "connection" to JsonValue.Str(connection.name),
        )
        if (report == null) {
            if (connection == ConnectionState.CONNECTED) return // nothing to say until the first report
            fields["state"] = JsonValue.Str(PrinterState.UNKNOWN.name)
            fields["message"] = JsonValue.Str(offMessage(printer))
            fields["observed_at_epoch_ms"] = int(clock())
            emitEvent("status_changed", fields)
            return
        }
        val snapshot = BambuReport.read(report)
        fields["state"] = JsonValue.Str(snapshot.state.name)
        snapshot.jobName?.let { fields["job_name"] = JsonValue.Str(it) }
        snapshot.progressPercent?.let { fields["progress_percent"] = int(it.toLong()) }
        snapshot.layer?.let { fields["layer"] = int(it.toLong()) }
        snapshot.totalLayers?.let { fields["total_layers"] = int(it.toLong()) }
        snapshot.remainingSeconds?.let { fields["remaining_seconds"] = int(it) }
        snapshot.message?.let { fields["message"] = JsonValue.Str(it) }
        // Off: its last report stays for reference, but the message says what is going on.
        if (connection != ConnectionState.CONNECTED) fields["message"] = JsonValue.Str(offMessage(printer))
        snapshot.nozzleCelsius?.let { fields["nozzle_celsius"] = celsius(it) }
        snapshot.nozzleTargetCelsius?.let { fields["nozzle_target_celsius"] = int(it.toLong()) }
        snapshot.bedCelsius?.let { fields["bed_celsius"] = celsius(it) }
        snapshot.bedTargetCelsius?.let { fields["bed_target_celsius"] = int(it.toLong()) }
        snapshot.lightOn?.let { fields["light_on"] = JsonValue.Bool(it) }
        fields.putAll(dev.skye.orcahandy.core.lan.BambuReport.cameraFields(snapshot))
        fields.putAll(BambuReport.fanFields(snapshot))
        fields.putAll(BambuReport.motionFields(snapshot))
        fields.putAll(BambuReport.filamentFields(snapshot))
        snapshot.speedLevel?.let { fields["speed_level"] = int(it.toLong()) }
        snapshot.jobStartedAtEpochMs?.let { fields["job_started_at_epoch_ms"] = int(it) }
        // Commands are signed by the plugin: they work whatever Developer Mode says.
        fields["controls_available"] = JsonValue.Bool(true)
        val observed = if (isLive(printer.serial)) clock() else lastReportAt[printer.serial] ?: clock()
        fields["observed_at_epoch_ms"] = int(observed)
        emitEvent("status_changed", fields)
    }

    private fun respond(request: GatewayEnvelope, vararg payload: Pair<String, JsonValue>) =
        deliver("response", request.type, request.requestId, linkedMapOf(*payload))

    private fun refuse(request: GatewayEnvelope, message: String) {
        OrcaLog.w(if (request.type == "submit_print") LogWords.PRINT else LogWords.PRINTER, "cloud: ${request.type} refused: $message")
        respond(request, "accepted" to JsonValue.Bool(false), "message" to JsonValue.Str(message))
    }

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

    companion object {
        private const val MAX_DEPTH = 32

        /** How long a printer's last report counts as current (BambuCloud asks for a fresh one well before). */
        const val LIVE_REPORT_MS = 300_000L
        /** Silent this long, and not listed as online by Bambu Cloud: the printer is off. */
        const val QUIET_MS = 120_000L

        /** The opaque gateway id of an account printer. */
        fun printerId(serial: String): String = CloudIds.printerId(serial)

        /** The serial behind an account printer's id, or null for any other printer. */
        fun serialOf(printerId: String): String? = CloudIds.serialOf(printerId)

        private fun int(value: Long) = JsonValue.Num(value.coerceAtLeast(0).toString())

        private fun celsius(value: Double) = JsonValue.Num(String.format(Locale.ROOT, "%.1f", value))
    }
}
