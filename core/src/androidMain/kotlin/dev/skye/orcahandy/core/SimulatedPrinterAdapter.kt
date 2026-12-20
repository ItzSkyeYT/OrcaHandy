package dev.skye.orcahandy.core

import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp

/**
 * Demo adapter: three simulated printers that speak gateway protocol v1.
 *
 * It sits on the far side of a [BridgeTransport], so the app runs exactly the
 * path a real adapter will use: typed request → encoder → transport →
 * adapter → v1 envelopes → strict decoder → repository → UI. Nothing here
 * touches the network, and every printer name says "Demo".
 *
 * Simulated time runs [timeScale] times faster than the wall clock so a whole
 * print can be watched in a few minutes. Temperatures approach their targets
 * exponentially; prints heat up, run, and finish; pause, resume, stop, and
 * temperature changes behave like a cautious real printer would. The head and
 * bed move inside a 256 mm cube once homed (the idle printer starts unhomed).
 */
class SimulatedPrinterAdapter internal constructor(
    private val clock: () -> Long,
    val timeScale: Int,
    private val runner: Runner,
) : BridgeTransport {
    constructor(timeScale: Int = DEFAULT_TIME_SCALE) : this(System::currentTimeMillis, timeScale, Runner.background())

    init {
        require(timeScale >= 1) { "timeScale must be at least 1" }
    }

    /** Where simulation work runs. Every state change happens on this one runner. */
    internal interface Runner {
        fun execute(task: () -> Unit)
        fun every(periodMs: Long, task: () -> Unit)
        fun shutdown()

        companion object {
            fun background(): Runner = object : Runner {
                private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
                    Thread(task, "demo-printer-adapter").apply { isDaemon = true }
                }

                override fun execute(task: () -> Unit) {
                    executor.execute(task)
                }

                override fun every(periodMs: Long, task: () -> Unit) {
                    executor.scheduleWithFixedDelay(task, periodMs, periodMs, TimeUnit.MILLISECONDS)
                }

                override fun shutdown() {
                    executor.shutdownNow()
                    executor.awaitTermination(1, TimeUnit.SECONDS)
                }
            }
        }
    }

    private class DemoFile(
        val file: JobFile,
        val title: String,
        val printSeconds: Long,
        val layers: Int,
        val nozzleCelsius: Int,
        val bedCelsius: Int,
    )

    private class DemoPrinter(
        val id: String,
        val name: String,
        val model: String,
        var connection: ConnectionState,
        val files: List<DemoFile>,
    ) {
        var state = PrinterState.IDLE
        var job: DemoFile? = null
        var elapsedSeconds = 0.0
        var nozzle = AMBIENT_CELSIUS
        var nozzleTarget = 0
        var bed = AMBIENT_CELSIUS
        var bedTarget = 0
        var message: String? = null
        var homed: Set<Axis> = Axis.entries.toSet()
        val position = Axis.entries.associateWith { 0.0 }.toMutableMap()

        /** The pretend AMS, on the printers that have one. */
        var filament: SimulatedFilament? = null

        /** Health messages and a waiting firmware update, to show those cards (issues #25 and #32). */
        var alerts: List<PrinterAlert> = emptyList()
        var firmwareNewVersion: String? = null
    }

    @Volatile
    private var listener: BridgeTransport.Listener? = null

    @Volatile
    private var running = false
    private var lastTickMs = 0L
    private val printers: List<DemoPrinter> = demoPrinters()

    override fun start(listener: BridgeTransport.Listener) {
        this.listener = listener
        running = true
        runner.execute {
            lastTickMs = clock()
            printers.forEach { emitPrinter(it) }
            printers.filter { it.isOnline }.forEach { emitStatus(it) }
        }
        runner.every(TICK_MS) { tick() }
    }

    override fun send(messageUtf8: ByteArray): BridgeSendResult {
        if (!running) return BridgeSendResult.NOT_STARTED
        // A real adapter validates its input too; the app's encoder must pass.
        val request = try {
            GatewayEnvelopeDecoder.parseEnvelope(GatewayEnvelopeDecoder.utf8(messageUtf8))
        } catch (error: GatewayProtocolException) {
            return BridgeSendResult.FAILED
        }
        if (request.kind != EnvelopeKind.REQUEST || request.requestId == null) return BridgeSendResult.FAILED
        runner.execute { handle(request) }
        return BridgeSendResult.QUEUED
    }

    override fun stop() {
        running = false
        runner.shutdown()
        listener = null
    }

    /** Advances the simulation to the current clock reading. Runs on the runner. */
    internal fun tick() {
        val now = clock()
        val elapsedRealMs = (now - lastTickMs).coerceAtLeast(0)
        lastTickMs = now
        val simulatedSeconds = elapsedRealMs / 1000.0 * timeScale
        for (printer in printers.filter { it.isOnline }) {
            val before = printer.state
            advance(printer, simulatedSeconds)
            if (printer.state != before) emitPrinter(printer)
            emitStatus(printer)
        }
    }

    private fun advance(printer: DemoPrinter, seconds: Double) {
        printer.nozzle = approach(printer.nozzle, printer.nozzleTarget, NOZZLE_TIME_CONSTANT_S, seconds)
        printer.bed = approach(printer.bed, printer.bedTarget, BED_TIME_CONSTANT_S, seconds)
        printer.filament?.advance(seconds)
        val job = printer.job ?: return
        when (printer.state) {
            PrinterState.PREPARING -> if (printer.isAtTemperature) {
                printer.state = PrinterState.PRINTING
                printer.message = null
            }
            PrinterState.PRINTING -> {
                printer.elapsedSeconds = (printer.elapsedSeconds + seconds).coerceAtMost(job.printSeconds.toDouble())
                if (printer.elapsedSeconds >= job.printSeconds) {
                    printer.state = PrinterState.FINISHED
                    printer.nozzleTarget = 0
                    printer.bedTarget = 0
                    printer.message = "Print finished"
                }
            }
            else -> Unit
        }
    }

    private fun handle(request: GatewayEnvelope) {
        val payload = request.payload.fields
        if (request.type == "list_printers") {
            respond(request, "printers" to JsonValue.Arr(printers.map(::summaryJson)))
            return
        }
        val printer = printers.firstOrNull { it.id == (payload["printer_id"] as? JsonValue.Str)?.value }
        when {
            printer == null -> refuse(request, "Unknown printer.")
            !printer.isOnline -> refuse(request, "${printer.name} is offline.")
            request.type == "list_files" ->
                respond(request, "files" to JsonValue.Arr(printer.files.map { fileJson(it.file) }))
            else -> command(request, printer)
        }
    }

    private fun command(request: GatewayEnvelope, printer: DemoPrinter) {
        val payload = request.payload.fields
        val outcome: String = when (request.type) {
            "pause" -> when (printer.state) {
                PrinterState.PRINTING, PrinterState.PREPARING -> {
                    printer.state = PrinterState.PAUSED
                    printer.message = "Paused"
                    "Paused"
                }
                else -> return refuse(request, "Nothing is printing.")
            }
            "resume" -> when (printer.state) {
                PrinterState.PAUSED -> {
                    // Like a real printer, resuming reheats to the job's temperatures if
                    // the heaters were switched off while paused.
                    printer.job?.let { job ->
                        if (printer.nozzleTarget == 0) printer.nozzleTarget = job.nozzleCelsius
                        if (printer.bedTarget == 0) printer.bedTarget = job.bedCelsius
                    }
                    printer.state = if (printer.isAtTemperature) PrinterState.PRINTING else PrinterState.PREPARING
                    printer.message = if (printer.state == PrinterState.PREPARING) "Heating" else null
                    "Resumed"
                }
                else -> return refuse(request, "The printer is not paused.")
            }
            "stop" -> when (printer.state) {
                PrinterState.PRINTING, PrinterState.PREPARING, PrinterState.PAUSED -> {
                    printer.state = PrinterState.IDLE
                    printer.job = null
                    printer.elapsedSeconds = 0.0
                    printer.nozzleTarget = 0
                    printer.bedTarget = 0
                    printer.message = "Print stopped"
                    "Print stopped"
                }
                else -> return refuse(request, "Nothing to stop.")
            }
            "set_nozzle_temperature" -> {
                val celsius = (payload["celsius"] as? JsonValue.Num)?.asLongOrNull()?.toInt()
                    ?: return refuse(request, "Invalid temperature.")
                printer.nozzleTarget = celsius
                if (celsius == 0) "Nozzle heater off" else "Nozzle target $celsius °C"
            }
            "set_bed_temperature" -> {
                val celsius = (payload["celsius"] as? JsonValue.Num)?.asLongOrNull()?.toInt()
                    ?: return refuse(request, "Invalid temperature.")
                printer.bedTarget = celsius
                if (celsius == 0) "Bed heater off" else "Bed target $celsius °C"
            }
            "submit_print" -> {
                if (printer.state in BUSY_STATES) return refuse(request, "${printer.name} is busy.")
                val fileId = ((payload["file"] as? JsonValue.Obj)?.fields?.get("id") as? JsonValue.Str)?.value
                val file = printer.files.firstOrNull { it.file.id == fileId }
                    ?: return refuse(request, "That file is not on ${printer.name}.")
                printer.job = file
                printer.elapsedSeconds = 0.0
                printer.nozzleTarget = file.nozzleCelsius
                printer.bedTarget = file.bedCelsius
                printer.state = PrinterState.PREPARING
                printer.message = "Heating"
                "Started ${file.title}"
            }
            in MOTION_REQUEST_TYPES -> motion(request, printer) ?: return
            else -> {
                val typed = try {
                    FilamentWire.command(request)
                } catch (error: GatewayProtocolException) {
                    return refuse(request, error.message ?: "That request isn't valid.")
                }
                val ams = printer.filament
                if (typed == null || ams == null) return refuse(request, "Not supported by the demo printer.")
                val result = ams.apply(typed, printer.state)
                if (!result.accepted) return refuse(request, result.message.orEmpty())
                result.message.orEmpty()
            }
        }
        emitPrinter(printer)
        emitStatus(printer)
        respond(request, "accepted" to JsonValue.Bool(true), "message" to JsonValue.Str(outcome), "confirmed" to JsonValue.Bool(true))
    }

    /** Moves, homes or extrudes like a careful printer; null after refusing. */
    private fun motion(request: GatewayEnvelope, printer: DemoPrinter): String? {
        val wanted = motionCommandOf(request, PrinterId(printer.id))
            ?: return null.also { refuse(request, "That move doesn't make sense.") }
        (wanted.validationProblem() ?: wanted.motionProblem(printer.state, printer.nozzle))?.let {
            refuse(request, it)
            return null
        }
        return when (wanted) {
            is PrinterCommand.Move -> {
                val now = printer.position.getValue(wanted.axis)
                val next = now + wanted.millimetres
                if (wanted.axis in printer.homed && next !in 0.0..DEMO_TRAVEL_MM) {
                    refuse(request, "That would go past the end of the ${wanted.axis.name} axis.")
                    return null
                }
                printer.position[wanted.axis] = next
                "Moved"
            }
            is PrinterCommand.Home -> {
                printer.homed = Axis.entries.toSet()
                Axis.entries.forEach { printer.position[it] = 0.0 }
                "Homing"
            }
            is PrinterCommand.Extrude -> "Extruder moved"
            is PrinterCommand.Calibrate -> "Calibration started"
        }
    }

    private fun refuse(request: GatewayEnvelope, message: String) =
        respond(request, "accepted" to JsonValue.Bool(false), "message" to JsonValue.Str(message))

    private fun respond(request: GatewayEnvelope, vararg payload: Pair<String, JsonValue>) =
        deliver("response", request.type, request.requestId, linkedMapOf(*payload))

    private fun emitPrinter(printer: DemoPrinter) =
        deliver("event", "printer_changed", null, summaryJson(printer).fields)

    private fun emitStatus(printer: DemoPrinter) {
        val fields = linkedMapOf<String, JsonValue>(
            "printer_id" to JsonValue.Str(printer.id),
            "connection" to JsonValue.Str(printer.connection.name),
            "state" to JsonValue.Str(printer.state.name),
        )
        printer.job?.let { job ->
            val fraction = (printer.elapsedSeconds / job.printSeconds).coerceIn(0.0, 1.0)
            fields["job_name"] = JsonValue.Str(job.title)
            // The epsilon keeps 37 % from truncating to 36 through floating-point error.
            fields["progress_percent"] = int((fraction * 100 + 1e-6).toLong().coerceIn(0, 100))
            fields["layer"] = int(if (printer.state == PrinterState.PREPARING) 0 else ceil(fraction * job.layers).toLong())
            fields["total_layers"] = int(job.layers.toLong())
            fields["remaining_seconds"] = int(ceil(job.printSeconds - printer.elapsedSeconds).toLong().coerceAtLeast(0))
        }
        printer.message?.let { fields["message"] = JsonValue.Str(it) }
        fields["nozzle_celsius"] = celsius(printer.nozzle)
        fields["nozzle_target_celsius"] = int(printer.nozzleTarget.toLong())
        fields["bed_celsius"] = celsius(printer.bed)
        fields["bed_target_celsius"] = int(printer.bedTarget.toLong())
        fields["homed_axes"] = JsonValue.Arr(printer.homed.sorted().map { JsonValue.Str(it.name) })
        printer.filament?.let { fields["filament"] = FilamentWire.encodeStatus(it.status) }
        if (printer.alerts.isNotEmpty()) {
            fields["alerts"] = JsonValue.Arr(
                printer.alerts.map { JsonValue.Obj(linkedMapOf("code" to JsonValue.Str(it.code), "level" to JsonValue.Str(it.level.name))) },
            )
        }
        printer.firmwareNewVersion?.let {
            fields["firmware_update"] = JsonValue.Bool(true)
            fields["firmware_new_version"] = JsonValue.Str(it)
        }
        fields["observed_at_epoch_ms"] = int(clock())
        deliver("event", "status_changed", null, fields)
    }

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

    private fun summaryJson(printer: DemoPrinter) = JsonValue.Obj(
        linkedMapOf(
            "printer_id" to JsonValue.Str(printer.id),
            "name" to JsonValue.Str(printer.name),
            "model" to JsonValue.Str(printer.model),
            "connection" to JsonValue.Str(printer.connection.name),
            "state" to JsonValue.Str(printer.state.name),
        ),
    )

    private fun fileJson(file: JobFile) = JsonValue.Obj(
        buildMap {
            put("id", JsonValue.Str(file.id))
            put("name", JsonValue.Str(file.name))
            file.sizeBytes?.let { put("size_bytes", int(it)) }
            put("source", JsonValue.Str(file.source.name))
        },
    )

    private val DemoPrinter.isOnline: Boolean
        get() = connection == ConnectionState.CONNECTED

    private val DemoPrinter.isAtTemperature: Boolean
        get() = abs(nozzle - nozzleTarget) <= NOZZLE_READY_TOLERANCE && abs(bed - bedTarget) <= BED_READY_TOLERANCE

    companion object {
        const val DEFAULT_TIME_SCALE = 30
        internal const val TICK_MS = 1_000L
        private const val AMBIENT_CELSIUS = 24.0
        private const val NOZZLE_TIME_CONSTANT_S = 25.0
        private const val BED_TIME_CONSTANT_S = 60.0
        private const val NOZZLE_READY_TOLERANCE = 3.0
        private const val BED_READY_TOLERANCE = 2.0

        /** How far each demo axis goes once homed. */
        private const val DEMO_TRAVEL_MM = 256.0
        private val BUSY_STATES = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)

        private fun int(value: Long) = JsonValue.Num(value.toString())

        private fun celsius(value: Double) = JsonValue.Num(String.format(Locale.ROOT, "%.1f", value))

        /** Moves [current] toward [target] (or ambient when the heater is off) with first-order lag. */
        private fun approach(current: Double, target: Int, timeConstantS: Double, seconds: Double): Double {
            val goal = if (target <= 0) AMBIENT_CELSIUS else target.toDouble()
            val next = goal + (current - goal) * exp(-seconds / timeConstantS)
            return if (abs(next - goal) < 0.05) goal else next
        }

        private fun demoFile(id: String, title: String, sizeBytes: Long, minutes: Long, layers: Int, nozzle: Int, bed: Int) =
            DemoFile(
                file = JobFile(id = id, name = "$title.3mf", sizeBytes = sizeBytes, source = JobSource.PRINTER_STORAGE),
                title = title,
                printSeconds = minutes * 60,
                layers = layers,
                nozzleCelsius = nozzle,
                bedCelsius = bed,
            )

        private fun demoPrinters(): List<DemoPrinter> {
            val clips = demoFile("demo-clips", "Cable clips ×12", 1_240_000, 54, 180, 220, 60)
            val stand = demoFile("demo-stand", "Phone stand", 3_480_000, 130, 410, 220, 60)
            val cube = demoFile("demo-cube", "Calibration cube", 410_000, 18, 100, 220, 60)
            val planter = demoFile("demo-planter", "Planter (vase mode)", 2_150_000, 185, 620, 250, 80)
            val workshop = DemoPrinter(
                id = "demo-workshop",
                name = "Demo · Workshop",
                model = "Simulated printer",
                connection = ConnectionState.CONNECTED,
                files = listOf(clips, stand, cube),
            ).apply {
                // Starts mid-print so the app has something to show at once.
                state = PrinterState.PRINTING
                job = clips
                elapsedSeconds = clips.printSeconds * 0.37
                nozzle = 219.6
                nozzleTarget = 220
                bed = 60.0
                bedTarget = 60
                filament = SimulatedFilament.demo(loaded = SlotRef(0, 1))
            }
            val studio = DemoPrinter(
                id = "demo-studio",
                name = "Demo · Studio",
                model = "Simulated printer",
                connection = ConnectionState.CONNECTED,
                files = listOf(cube, planter, stand),
            ).apply {
                // Just switched on: it asks to home before the first move.
                homed = emptySet()
                filament = SimulatedFilament.demo()
                // An AMS note and a waiting update, so those cards can be seen.
                alerts = listOf(PrinterAlert("0700_0100_0003_0001", AlertLevel.COMMON))
                firmwareNewVersion = "01.03.00.00"
            }
            val garage = DemoPrinter(
                id = "demo-garage",
                name = "Demo · Garage",
                model = "Simulated printer (offline)",
                connection = ConnectionState.DISCONNECTED,
                files = emptyList(),
            ).apply { state = PrinterState.UNKNOWN }
            return listOf(workshop, studio, garage)
        }
    }
}
