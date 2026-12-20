package dev.skye.orcahandy.core

/**
 * Builds v1 request envelopes from typed domain values.
 *
 * There is deliberately no way to encode an arbitrary type or payload: every
 * request here corresponds to one allow-listed type of the gateway protocol
 * (v1), and the payload is built from typed fields.
 * Callers apply [validationProblem] and [cloudConsentProblem] first; the
 * encoder only encodes.
 */
internal object GatewayRequestEncoder {
    fun listPrinters(requestId: String): String =
        request("list_printers", requestId, emptyMap())

    fun listFiles(requestId: String, printerId: PrinterId): String =
        request("list_files", requestId, mapOf("printer_id" to JsonValue.Str(printerId.value)))

    /** The allow-listed request type for [command]; responses must echo it. */
    fun commandType(command: PrinterCommand): String = when (command) {
        is PrinterCommand.Pause -> "pause"
        is PrinterCommand.Resume -> "resume"
        is PrinterCommand.Stop -> "stop"
        is PrinterCommand.SetNozzleTemperature -> "set_nozzle_temperature"
        is PrinterCommand.SetBedTemperature -> "set_bed_temperature"
        is PrinterCommand.SetLight -> "set_light"
        is PrinterCommand.SetVideoRecording -> "set_video_recording"
        is PrinterCommand.SetFan -> "set_fan"
        is PrinterCommand.SetAirduct -> "set_airduct"
        is PrinterCommand.SetSpeed -> "set_speed"
        is PrinterCommand.Motion -> command.requestType()
        is FilamentCommand -> FilamentWire.requestType(command)
    }

    fun command(requestId: String, command: PrinterCommand): String {
        val payload = buildMap {
            put("printer_id", JsonValue.Str(command.printerId.value))
            when (command) {
                is PrinterCommand.SetNozzleTemperature -> put("celsius", JsonValue.Num(command.celsius.toString()))
                is PrinterCommand.SetBedTemperature -> put("celsius", JsonValue.Num(command.celsius.toString()))
                is PrinterCommand.SetLight -> put("on", JsonValue.Bool(command.on))
                is PrinterCommand.SetVideoRecording -> put("on", JsonValue.Bool(command.on))
                is PrinterCommand.SetFan -> {
                    put("fan_id", JsonValue.Num(command.fanId.toString()))
                    put("percent", JsonValue.Num(command.percent.toString()))
                }
                is PrinterCommand.SetSpeed -> put("level", JsonValue.Num(command.level.toString()))
                is PrinterCommand.SetAirduct -> put("mode", JsonValue.Num(command.mode.toString()))
                is PrinterCommand.Pause, is PrinterCommand.Resume, is PrinterCommand.Stop -> Unit
                is PrinterCommand.Motion -> putAll(command.payload())
                is FilamentCommand -> putAll(FilamentWire.requestFields(command))
            }
        }
        return request(commandType(command), requestId, payload)
    }

    fun submitPrint(requestId: String, request: PrintRequest): String {
        val file = buildMap {
            put("id", JsonValue.Str(request.file.id))
            put("name", JsonValue.Str(request.file.name))
            // An unknown size is omitted rather than guessed.
            request.file.sizeBytes?.let { put("size_bytes", JsonValue.Num(it.toString())) }
            put("source", JsonValue.Str(request.file.source.name))
        }
        return request(
            "submit_print",
            requestId,
            mapOf(
                "printer_id" to JsonValue.Str(request.printerId.value),
                "file" to JsonValue.Obj(file),
                "cloud_mode" to JsonValue.Str(request.cloudMode.name),
                "confirm_upload_to_cloud" to JsonValue.Bool(request.confirmUploadToCloud),
                "use_ams" to JsonValue.Bool(request.useAms),
                "plate" to JsonValue.Num(request.plate.toString()),
                "bed_leveling" to JsonValue.Bool(request.bedLeveling),
                "flow_cali" to JsonValue.Bool(request.flowCalibration),
                "timelapse" to JsonValue.Bool(request.timelapse),
            ) + (request.mapping?.let { mapping ->
                mapOf(
                    "ams_mapping" to JsonValue.Str(mapping.amsMapping()),
                    "ams_mapping2" to JsonValue.Str(mapping.amsMapping2()),
                )
            } ?: emptyMap()),
        )
    }

    private fun request(type: String, requestId: String, payload: Map<String, JsonValue>): String {
        check(type in GatewayEnvelopeDecoder.REQUEST_TYPES) { "not an allow-listed request type" }
        require(requestId.isNotEmpty()) { "request_id must not be empty" }
        return JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(GatewayEnvelopeDecoder.SUPPORTED_VERSION.toString()),
                "kind" to JsonValue.Str("request"),
                "type" to JsonValue.Str(type),
                "request_id" to JsonValue.Str(requestId),
                "payload" to JsonValue.Obj(payload),
            ),
        ).render()
    }
}

/** Compact RFC 8259 rendering. Control characters are always escaped. */
internal fun JsonValue.render(): String = StringBuilder().also { renderTo(it) }.toString()

private fun JsonValue.renderTo(out: StringBuilder) {
    when (this) {
        is JsonValue.Obj -> {
            out.append('{')
            fields.entries.forEachIndexed { index, (key, value) ->
                if (index > 0) out.append(',')
                renderString(key, out)
                out.append(':')
                value.renderTo(out)
            }
            out.append('}')
        }
        is JsonValue.Arr -> {
            out.append('[')
            items.forEachIndexed { index, value ->
                if (index > 0) out.append(',')
                value.renderTo(out)
            }
            out.append(']')
        }
        is JsonValue.Str -> renderString(value, out)
        is JsonValue.Num -> out.append(literal)
        is JsonValue.Bool -> out.append(if (value) "true" else "false")
        JsonValue.Null -> out.append("null")
    }
}

private fun renderString(value: String, out: StringBuilder) {
    out.append('"')
    for (c in value) {
        when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> out.append(c)
        }
    }
    out.append('"')
}
