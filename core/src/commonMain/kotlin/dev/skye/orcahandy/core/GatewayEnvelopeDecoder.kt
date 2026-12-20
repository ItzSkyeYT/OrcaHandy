package dev.skye.orcahandy.core


/** A bridge message that is not a supported v1 envelope. The message never quotes input values. */
class GatewayProtocolException(message: String) : IllegalArgumentException(message)

enum class EnvelopeKind {
    EVENT,
    REQUEST,
    RESPONSE,
}

/** A validated v1 envelope. The payload stays internal until it is mapped to a typed value. */
class GatewayEnvelope internal constructor(
    val kind: EnvelopeKind,
    val type: String,
    val requestId: String?,
    internal val payload: JsonValue.Obj,
)

/**
 * Kotlin side of the gateway protocol, v1.
 *
 * Any adapter that receives bridge messages (the future JNI layer, or the
 * temporary companion bridge) passes them through [decodeEvent]. Valid event
 * envelopes become typed [GatewayEvent]s; everything else becomes a
 * [GatewayEvent.GatewayError] with [PROTOCOL_ERROR_CODE], so an unchecked map
 * never reaches domain or UI state.
 *
 * Envelope rules mirror tools/gateway_protocol.py and are pinned by the shared
 * cases in core/src/androidHostTest/resources/protocol/gateway-v1-envelopes.json.
 */
object GatewayEnvelopeDecoder {
    const val SUPPORTED_VERSION = 1
    const val PROTOCOL_ERROR_CODE = "bridge_protocol_error"

    /** Must match MAX_NESTING_DEPTH in tools/gateway_protocol.py. */
    const val MAX_NESTING_DEPTH = 32

    /** `homed_axes` lists at most this many names (X, Y, Z, and room for a few more). */
    private const val MAX_AXES = 8
    private const val MAX_ALERTS = 32

    /** Sanity ranges for reported temperatures; adapters normalize sensor glitches first. */
    private val READ_CELSIUS = -50.0..600.0
    private val READ_TARGET_CELSIUS = 0..600

    val EVENT_TYPES: Set<String> = setOf(
        "auth_changed",
        "printer_changed",
        "status_changed",
        "job_changed",
        "command_finished",
        "gateway_error",
    )

    val REQUEST_TYPES: Set<String> = setOf(
        "list_printers",
        "list_files",
        "pause",
        "resume",
        "stop",
        "set_nozzle_temperature",
        "set_bed_temperature",
        "set_light",
        "set_video_recording",
        "set_fan",
        "set_airduct",
        "set_speed",
        "submit_print",
        "open_camera",
        "close_camera",
    ) + MOTION_REQUEST_TYPES + FilamentWire.REQUEST_TYPES

    private val FORBIDDEN_KEYS: Set<String> = setOf(
        "raw_command",
        "raw_gcode",
        "mqtt_topic",
        "payload_passthrough",
        "access_code",
        "private_key",
        "secret",
        "token",
        "password",
        "authorization",
        "auth_header",
        "vendor_payload",
    )

    /** Validates one v1 envelope of any kind, or throws [GatewayProtocolException]. */
    fun parseEnvelope(message: String): GatewayEnvelope {
        val decoded = StrictJsonParser.parse(message, MAX_NESTING_DEPTH)
        if (decoded !is JsonValue.Obj) reject("envelope must be a JSON object")
        val fields = decoded.fields

        // Version is checked before anything else is read, so a future version
        // can never be half-interpreted by this decoder.
        val version = fields["version"]
        if (version !is JsonValue.Num || version.asLongOrNull() != SUPPORTED_VERSION.toLong()) {
            reject("unsupported protocol version")
        }

        checkForbiddenKeys(decoded)

        val kind = when ((fields["kind"] as? JsonValue.Str)?.value) {
            "event" -> EnvelopeKind.EVENT
            "request" -> EnvelopeKind.REQUEST
            "response" -> EnvelopeKind.RESPONSE
            else -> reject("unsupported message kind")
        }
        val type = (fields["type"] as? JsonValue.Str)?.value ?: reject("message type must be a string")
        when (kind) {
            EnvelopeKind.EVENT -> if (type !in EVENT_TYPES) reject("unsupported event type")
            EnvelopeKind.REQUEST -> if (type !in REQUEST_TYPES) reject("unsupported request type")
            EnvelopeKind.RESPONSE -> if (type !in REQUEST_TYPES && type !in EVENT_TYPES) {
                reject("unsupported response type")
            }
        }

        val payload = fields["payload"] as? JsonValue.Obj ?: reject("payload must be a JSON object")

        val requestId = when (val raw = fields["request_id"]) {
            null, JsonValue.Null -> null
            is JsonValue.Str -> raw.value.ifEmpty { reject("request_id must be a non-empty string") }
            else -> reject("request_id must be a non-empty string")
        }

        return GatewayEnvelope(kind, type, requestId, payload)
    }

    /** Decodes one event envelope. Never throws for bad input: it returns a protocol [GatewayEvent.GatewayError]. */
    fun decodeEvent(message: String): GatewayEvent =
        try {
            eventFrom(parseEnvelope(message))
        } catch (error: GatewayProtocolException) {
            protocolError(error.message ?: "rejected")
        }

    /** Byte form for the native callback, which delivers `message_utf8` plus a length. */
    fun decodeEvent(messageUtf8: ByteArray): GatewayEvent =
        try {
            decodeEvent(utf8(messageUtf8))
        } catch (error: GatewayProtocolException) {
            protocolError(error.message ?: "rejected")
        }

    /** Strict UTF-8 decoding: malformed input is a protocol error, never replacement characters. */
    internal fun utf8(messageUtf8: ByteArray): String =
        try {
            messageUtf8.decodeToString(throwOnInvalidSequence = true)
        } catch (error: CharacterCodingException) {
            reject("message is not valid UTF-8")
        }

    internal fun protocolError(reason: String): GatewayEvent.GatewayError =
        GatewayEvent.GatewayError(PROTOCOL_ERROR_CODE, "Rejected bridge message: $reason")

    /**
     * A query response (`list_printers`, `list_files`) may report failure as
     * `{"accepted": false, "message"?: string}` instead of data. Returns the
     * adapter's user-facing reason, or null when the response carries data.
     */
    internal fun refusalFrom(envelope: GatewayEnvelope): String? {
        check(envelope.kind == EnvelopeKind.RESPONSE)
        val payload = PayloadReader(envelope.type, envelope.payload.fields)
        if (payload.optionalBoolean("accepted") != false) return null
        return payload.optionalString("message") ?: "The printer gateway refused the request."
    }

    /** Payload of a `list_printers` response: `{"printers": [printer, ...]}`. */
    internal fun printersFrom(envelope: GatewayEnvelope): List<PrinterSummary> {
        check(envelope.kind == EnvelopeKind.RESPONSE && envelope.type == "list_printers")
        return PayloadReader(envelope.type, envelope.payload.fields)
            .objectList("printers")
            .map(::printerSummaryFrom)
    }

    /** Payload of a `list_files` response: `{"files": [file, ...]}`. */
    internal fun filesFrom(envelope: GatewayEnvelope): List<JobFile> {
        check(envelope.kind == EnvelopeKind.RESPONSE && envelope.type == "list_files")
        return PayloadReader(envelope.type, envelope.payload.fields)
            .objectList("files")
            .map(::jobFileFrom)
    }

    /**
     * Payload of a command or `submit_print` response:
     * `{"accepted": bool, "message"?: string, "confirmed"?: bool}`.
     */
    internal fun commandResultFrom(envelope: GatewayEnvelope): CommandResult {
        check(envelope.kind == EnvelopeKind.RESPONSE)
        val payload = PayloadReader(envelope.type, envelope.payload.fields)
        val accepted = payload.boolean("accepted")
        return CommandResult(
            accepted = accepted,
            operationId = envelope.requestId,
            message = payload.optionalString("message"),
            confirmed = accepted && payload.optionalBoolean("confirmed") == true,
        )
    }

    internal fun eventFrom(envelope: GatewayEnvelope): GatewayEvent {
        if (envelope.kind != EnvelopeKind.EVENT) reject("expected an event envelope")
        val payload = PayloadReader(envelope.type, envelope.payload.fields)
        return when (envelope.type) {
            "auth_changed" -> GatewayEvent.AuthChanged(
                payload.strictEnum("state", AuthState.entries),
            )
            "printer_changed" -> GatewayEvent.PrinterChanged(printerSummaryFrom(payload))
            "status_changed" -> GatewayEvent.StatusChanged(
                PrinterStatus(
                    printerId = PrinterId(payload.nonEmptyString("printer_id")),
                    connection = payload.lenientEnum("connection", ConnectionState.entries, ConnectionState.UNKNOWN),
                    state = payload.lenientEnum("state", PrinterState.entries, PrinterState.UNKNOWN),
                    jobName = payload.optionalString("job_name"),
                    progressPercent = payload.optionalInt("progress_percent", 0..100),
                    layer = payload.optionalInt("layer", 0..Int.MAX_VALUE),
                    totalLayers = payload.optionalInt("total_layers", 0..Int.MAX_VALUE),
                    remainingSeconds = payload.optionalLong("remaining_seconds", 0..Long.MAX_VALUE),
                    message = payload.optionalString("message"),
                    nozzleCelsius = payload.optionalDouble("nozzle_celsius", READ_CELSIUS),
                    nozzleTargetCelsius = payload.optionalInt("nozzle_target_celsius", READ_TARGET_CELSIUS),
                    bedCelsius = payload.optionalDouble("bed_celsius", READ_CELSIUS),
                    bedTargetCelsius = payload.optionalInt("bed_target_celsius", READ_TARGET_CELSIUS),
                    controlsAvailable = payload.optionalBoolean("controls_available"),
                    controlsNote = payload.optionalString("controls_note"),
                    lightOn = payload.optionalBoolean("light_on"),
                    videoRecording = payload.optionalBoolean("video_recording"),
                    printerTimelapse = payload.optionalBoolean("printer_timelapse"),
                    fans = payload.optionalObjectList("fans").map { fan ->
                        FanStatus(
                            id = fan.int("id", FanIds.RANGE),
                            percent = fan.optionalInt("percent", 0..100),
                            // A control this app doesn't know yet is treated as "the printer runs it".
                            control = fan.lenientEnum("control", FanControl.entries, FanControl.AUTO),
                        )
                    },
                    airductMode = payload.optionalInt("airduct_mode", -1..255),
                    airductSubMode = payload.optionalInt("airduct_sub_mode", -1..255),
                    airduct = payload.optionalBoolean("airduct") ?: false,
                    airductModes = payload.optionalIntList("airduct_modes", 0..255, maxItems = 8),
                    stagePlan = payload.optionalIntList("stage_plan", -1..255, maxItems = 64),
                    stageNow = payload.optionalInt("stage_now", -1..255),
                    speedLevel = payload.optionalInt("speed_level", 1..4),
                    jobStartedAtEpochMs = payload.optionalLong("job_started_at_epoch_ms", 0..Long.MAX_VALUE),
                    // Axis names this app doesn't know (a newer adapter's) are left out.
                    homedAxes = payload.optionalStringList("homed_axes", maxItems = MAX_AXES)
                        ?.mapNotNull { name -> Axis.entries.firstOrNull { it.name == name } }
                        ?.toSet(),
                    motorNoiseCalibration = payload.optionalBoolean("motor_noise_calibration") ?: false,
                    filament = payload.optionalObject("filament")?.let(FilamentWire::decodeStatus),
                    // Codes that don't look like Bambu's are left out; a level this app doesn't know reads as unknown.
                    alerts = payload.optionalObjectList("alerts").take(MAX_ALERTS).mapNotNull { alert ->
                        val code = alert.optionalString("code")?.takeIf { PrinterAlert.CODE.matches(it) } ?: return@mapNotNull null
                        PrinterAlert(code, alert.lenientEnum("level", AlertLevel.entries, AlertLevel.UNKNOWN))
                    },
                    firmwareUpdate = payload.optionalBoolean("firmware_update") ?: false,
                    firmwareNewVersion = FirmwareOffer.cleanVersion(payload.optionalString("firmware_new_version")),
                    observedAtEpochMs = payload.long("observed_at_epoch_ms", 0..Long.MAX_VALUE),
                ),
            )
            "job_changed" -> GatewayEvent.JobChanged(
                printerId = PrinterId(payload.nonEmptyString("printer_id")),
                job = payload.optionalObject("job")?.let(::jobFileFrom),
            )
            "command_finished" -> GatewayEvent.CommandFinished(
                CommandResult(
                    accepted = payload.boolean("accepted"),
                    operationId = envelope.requestId,
                    message = payload.optionalString("message"),
                ),
            )
            "gateway_error" -> GatewayEvent.GatewayError(
                code = payload.nonEmptyString("code"),
                message = payload.string("message"),
                printerId = payload.optionalString("printer_id")?.takeIf { it.isNotEmpty() }?.let(::PrinterId),
            )
            // Unreachable while EVENT_TYPES and this mapping agree; kept as a
            // rejection so a new allow-listed type cannot slip through unmapped.
            else -> reject("event type has no mapping")
        }
    }

    private fun jobFileFrom(job: PayloadReader): JobFile = JobFile(
        id = job.nonEmptyString("id"),
        name = job.string("name"),
        sizeBytes = job.optionalLong("size_bytes", 0..Long.MAX_VALUE),
        source = job.strictEnum("source", JobSource.entries),
    )

    private fun printerSummaryFrom(payload: PayloadReader): PrinterSummary = PrinterSummary(
        id = PrinterId(payload.nonEmptyString("printer_id")),
        name = payload.string("name"),
        model = payload.optionalString("model"),
        connection = payload.lenientEnum("connection", ConnectionState.entries, ConnectionState.UNKNOWN),
        state = payload.lenientEnum("state", PrinterState.entries, PrinterState.UNKNOWN),
        firmware = payload.optionalString("firmware"),
    )

    private fun checkForbiddenKeys(value: JsonValue) {
        when (value) {
            is JsonValue.Obj -> for ((key, child) in value.fields) {
                val canonical = key.lowercase()
                // Report the allow-list name, not the raw key text.
                if (canonical in FORBIDDEN_KEYS) reject("forbidden field: $canonical")
                checkForbiddenKeys(child)
            }
            is JsonValue.Arr -> value.items.forEach(::checkForbiddenKeys)
            else -> Unit
        }
    }

    private fun reject(reason: String): Nothing = throw GatewayProtocolException(reason)

    /**
     * Typed field access for one payload object. Failure messages name the
     * event type and field (both from our own allow-lists), never the value.
     */
    internal class PayloadReader(
        private val type: String,
        private val fields: Map<String, JsonValue>,
        private val prefix: String = "",
    ) {
        fun string(name: String): String =
            optionalString(name) ?: invalid(name, "is required")

        fun nonEmptyString(name: String): String =
            string(name).ifEmpty { invalid(name, "must not be empty") }

        fun optionalString(name: String): String? = when (val value = fields[name]) {
            null, JsonValue.Null -> null
            is JsonValue.Str -> value.value
            else -> invalid(name, "must be a string")
        }

        fun boolean(name: String): Boolean =
            optionalBoolean(name) ?: invalid(name, "is required")

        fun optionalBoolean(name: String): Boolean? = when (val value = fields[name]) {
            is JsonValue.Bool -> value.value
            null, JsonValue.Null -> null
            else -> invalid(name, "must be a boolean")
        }

        fun optionalDouble(name: String, range: ClosedFloatingPointRange<Double>): Double? =
            when (val value = fields[name]) {
                null, JsonValue.Null -> null
                is JsonValue.Num -> {
                    val number = value.literal.toDoubleOrNull()?.takeIf { it.isFinite() }
                        ?: invalid(name, "must be a finite number")
                    if (number !in range) invalid(name, "is out of range")
                    number
                }
                else -> invalid(name, "must be a number")
            }

        fun long(name: String, range: LongRange): Long =
            optionalLong(name, range) ?: invalid(name, "is required")

        fun optionalLong(name: String, range: LongRange): Long? = when (val value = fields[name]) {
            null, JsonValue.Null -> null
            is JsonValue.Num -> {
                val number = value.asLongOrNull() ?: invalid(name, "must be an integer")
                if (number !in range) invalid(name, "is out of range")
                number
            }
            else -> invalid(name, "must be an integer")
        }

        fun int(name: String, range: IntRange): Int =
            optionalInt(name, range) ?: invalid(name, "is required")

        fun optionalInt(name: String, range: IntRange): Int? =
            optionalLong(name, range.first.toLong()..range.last.toLong())?.toInt()

        fun objectList(name: String): List<PayloadReader> = when (val value = fields[name]) {
            is JsonValue.Arr -> value.items.mapIndexed { index, item ->
                (item as? JsonValue.Obj)?.let { PayloadReader(type, it.fields, prefix = "$prefix$name[$index].") }
                    ?: invalid("$name[$index]", "must be an object")
            }
            null, JsonValue.Null -> invalid(name, "is required")
            else -> invalid(name, "must be an array")
        }

        fun optionalObjectList(name: String): List<PayloadReader> = when (fields[name]) {
            null, JsonValue.Null -> emptyList()
            else -> objectList(name)
        }

        /** An optional array of whole numbers in [range], at most [maxItems] long; empty when absent. */
        fun optionalIntList(name: String, range: IntRange, maxItems: Int): List<Int> = when (val value = fields[name]) {
            null, JsonValue.Null -> emptyList()
            is JsonValue.Arr -> {
                if (value.items.size > maxItems) invalid(name, "has too many items")
                value.items.mapIndexed { index, item ->
                    ((item as? JsonValue.Num)?.literal?.toIntOrNull()?.takeIf { it in range }) ?: invalid("$name[$index]", "must be a whole number in $range")
                }
            }
            else -> invalid(name, "must be an array")
        }

        /** An optional array of strings, at most [maxItems] long. */
        fun optionalStringList(name: String, maxItems: Int): List<String>? = when (val value = fields[name]) {
            null, JsonValue.Null -> null
            is JsonValue.Arr -> {
                if (value.items.size > maxItems) invalid(name, "has too many items")
                value.items.mapIndexed { index, item -> (item as? JsonValue.Str)?.value ?: invalid("$name[$index]", "must be a string") }
            }
            else -> invalid(name, "must be an array")
        }

        fun optionalObject(name: String): PayloadReader? = when (val value = fields[name]) {
            null, JsonValue.Null -> null
            is JsonValue.Obj -> PayloadReader(type, value.fields, prefix = "$prefix$name.")
            else -> invalid(name, "must be an object or null")
        }

        /** For enums with no UNKNOWN member: an unrecognized value is a protocol error. */
        fun <E : Enum<E>> strictEnum(name: String, values: List<E>): E {
            val raw = string(name)
            return values.firstOrNull { it.name == raw } ?: invalid(name, "has an unsupported value")
        }

        /** For enums with an UNKNOWN member: newer adapter states degrade to UNKNOWN. */
        fun <E : Enum<E>> lenientEnum(name: String, values: List<E>, unknown: E): E {
            val raw = string(name)
            return values.firstOrNull { it.name == raw } ?: unknown
        }

        /** Rejects the payload, naming [name] (never its value). */
        fun fail(name: String, problem: String): Nothing = invalid(name, problem)

        private fun invalid(name: String, problem: String): Nothing =
            throw GatewayProtocolException("invalid $type payload: $prefix$name $problem")
    }
}
