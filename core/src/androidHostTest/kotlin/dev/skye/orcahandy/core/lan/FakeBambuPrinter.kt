package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A pretend Bambu Lab printer on top of [FakeMqttBroker], shaped like the
 * reports a P2S sends (field names only; no real values). It answers
 * pushall with a full report, get_version with an "ota" module, and echoes
 * commands with a result, refusing them when Developer Mode is off.
 */
internal class FakeBambuPrinter(
    val serial: String = "22E00TEST000001",
    val accessCode: String = "test1234",
    @Volatile var developerMode: Boolean = true,
    @Volatile var echoCommands: Boolean = true,
) : Closeable {
    val broker = FakeMqttBroker(expectedUsername = "bblp", expectedPassword = accessCode)
    val commands = CopyOnWriteArrayList<JsonValue.Obj>()
    /** Commands sent under "camera" (the video recording switch). */
    val cameraCommands = CopyOnWriteArrayList<JsonValue.Obj>()
    /** The printer's own video recording, as `ipcam.ipcam_record` reports it. */
    @Volatile var recording: String = "enable"

    @Volatile
    var gcodeState = "RUNNING"

    @Volatile
    var percent = 42

    @Volatile
    var printError = 0L

    /** Extra fields for the next echoes, for example `,"errno":-2,"soft_temp":45` (a refused filament change). */
    @Volatile
    var echoExtra = ""

    val port: Int get() = broker.port
    private val report = "device/$serial/report"

    init {
        broker.onPublish = { topic, payload ->
            if (topic == "device/$serial/request") onRequest(String(payload, Charsets.UTF_8))
        }
    }

    private fun onRequest(json: String) {
        val request = StrictJsonParser.parse(json, maxDepth = 16) as JsonValue.Obj
        (request.fields["pushing"] as? JsonValue.Obj)?.let { if (it.str("command") == "pushall") sendFullReport() }
        (request.fields["info"] as? JsonValue.Obj)?.let { if (it.str("command") == "get_version") sendVersion() }
        (request.fields["camera"] as? JsonValue.Obj)?.let { camera ->
            cameraCommands += camera
            if (!echoCommands) return@let
            // As a P2S answers Bambu Studio's command_ipcam_record: the command and control back under "camera", no result.
            val control = camera.str("control").orEmpty()
            broker.publishToClient(
                report,
                """{"camera":{"command":"${camera.str("command")}","sequence_id":"${camera.str("sequence_id")}","control":"$control"}}""",
            )
            if (camera.str("command") == "ipcam_record_set") {
                recording = control
                sendPartial(""""ipcam":{"ipcam_record":"$control"}""")
            }
        }
        (request.fields["print"] as? JsonValue.Obj)?.let { print ->
            commands += print
            val command = print.str("command")
            val sequence = print.str("sequence_id")
            if (!echoCommands) return@let
            if (!developerMode) {
                echo(command, sequence, "failed", "mqtt message verify failed")
                return@let
            }
            when (command) {
                "pause" -> gcodeState = "PAUSE"
                "resume" -> gcodeState = "RUNNING"
                "stop" -> gcodeState = "FAILED"
            }
            echo(command, sequence, if (command == "gcode_line") "SUCCESS" else "success", if (command == "gcode_line") "SUCCESS" else "")
            if (command in setOf("pause", "resume", "stop")) sendPartial(""""gcode_state":"$gcodeState"""")
        }
    }

    private fun JsonValue.Obj.str(name: String) = (fields[name] as? JsonValue.Str)?.value

    private fun funField(): String = if (developerMode) "193FF9CB7" else "1B3FF9CB7"

    fun sendFullReport() = broker.publishToClient(
        report,
        """{"print":{"command":"push_status","msg":0,"sequence_id":"2021","gcode_state":"$gcodeState",""" +
            """"subtask_name":"Bracket v2","gcode_file":"/data/Metadata/plate_1.gcode","mc_percent":$percent,""" +
            """"mc_remaining_time":95,"layer_num":120,"total_layer_num":300,"stg_cur":0,"print_error":$printError,""" +
            """"nozzle_temper":219.6875,"nozzle_target_temper":220,"bed_temper":59.9,"bed_target_temper":60,""" +
            """"fun":"${funField()}","ipcam":{"ipcam_record":"$recording","timelapse":"disable"},"hms":[],"ams":{"ams":[{"id":"0","tray":[{"id":"0"}]}]}}}""",
    )

    /** Newer firmware: temperatures packed as (target << 16) | current under `device`, no classic fields. */
    fun sendPackedReport(nozzle: Int, nozzleTarget: Int, bed: Int, bedTarget: Int) = broker.publishToClient(
        report,
        """{"print":{"command":"push_status","gcode_state":"PREPARE","subtask_name":"Packed","mc_percent":0,""" +
            """"stg_cur":2,"fun":"${funField()}","device":{"extruder":{"state":0,"info":[{"id":0,"temp":${(nozzleTarget shl 16) or nozzle}}]},""" +
            """"bed":{"info":{"temp":${(bedTarget shl 16) or bed}}}}}}""",
    )

    fun sendPartial(fields: String) = broker.publishToClient(report, """{"print":{"command":"push_status",$fields}}""")

    private fun sendVersion() = broker.publishToClient(
        report,
        """{"info":{"command":"get_version","sequence_id":"0","module":[{"name":"ota","product_name":"Bambu Lab P2S","sw_ver":"01.03.00.00"},""" +
            """{"name":"mc","sw_ver":"00.00.30.00"}]}}""",
    )

    private fun echo(command: String?, sequence: String?, result: String, reason: String) = broker.publishToClient(
        report,
        """{"print":{"command":"$command","sequence_id":"$sequence","result":"$result","reason":"$reason"$echoExtra}}""",
    )

    override fun close() = broker.close()
}
