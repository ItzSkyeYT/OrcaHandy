package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.GatewayException
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.monotonicNanos
import dev.skye.orcahandy.core.net.ByteConnection
import dev.skye.orcahandy.core.net.describeConnectionFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * LanPrinterProbe's shared successor (OrcaHandy on iOS): the add-printer screen's "Connect" button.
 * One short connection proves the address, serial number and access code before anything is saved, and records
 * the printer's certificate fingerprint so later connections insist on the same printer. Same steps and words as
 * LanPrinterProbe, on [MqttClient]; Android keeps LanPrinterProbe until this one has run against a printer.
 */
object LanProbe {
    data class Result(
        val certificateSha256: String,
        /** For example "Bambu Lab P2S", from the printer itself or the serial prefix. */
        val model: String?,
        val firmware: String?,
        val state: PrinterState,
        /** Whether commands will work: Developer Mode on (true), off (false), or unknown (null). */
        val developerMode: Boolean?,
    )

    /** Opens the probe's TLS connection; [seen] must receive the certificate fingerprint. */
    fun interface Opener {
        fun open(form: LanPrinterForm, pinnedSha256: String?, seen: (String) -> Unit): ByteConnection
    }

    /**
     * Connects, checks credentials, and waits up to [reportTimeoutMs] for the first status report.
     *
     * @throws GatewayException with a user-facing message when anything is wrong.
     */
    suspend fun probe(
        form: LanPrinterForm,
        opener: Opener,
        pinnedSha256: String? = null,
        reportTimeoutMs: Long = 12_000,
    ): Result = withContext(Dispatchers.IO) {
        val input = form.normalized()
        val state = ProbeState()
        val reportTopic = "device/${input.serial}/report"
        val startedAt = monotonicNanos()
        fun took() = (monotonicNanos() - startedAt) / 1_000_000
        OrcaLog.i(LogWords.PRINTER, "probe: connecting to ${input.host} for ${Redact.serial(input.serial)} (access code ${Redact.presence(input.accessCode)}, pin ${if (pinnedSha256 == null) "none" else "set"})")
        val mqtt = MqttClient(
            open = { opener.open(input, pinnedSha256) { state.fingerprint = it } },
            clientId = "orca-mobile-setup",
            username = LanTransport.MQTT_USERNAME,
            password = input.accessCode.encodeToByteArray(),
            keepAliveSeconds = LanTransport.KEEP_ALIVE_SECONDS,
            describeFailure = ::describeConnectionFailure,
        )
        try {
            mqtt.connect(
                onMessage = { topic, payload ->
                    if (topic != reportTopic) return@connect
                    val message = runCatching { StrictJsonParser.parse(payload.decodeToString(), maxDepth = 64) as? JsonValue.Obj }
                        .logFailure(LogWords.PRINTER, "probe: reading a report").getOrNull()
                        ?: return@connect
                    (message.fields["info"] as? JsonValue.Obj)?.let { info -> readVersion(info)?.let { state.version = it } }
                    val print = message.fields["print"] as? JsonValue.Obj
                    val command = (print?.fields?.get("command") as? JsonValue.Str)?.value
                    if (print != null && (command == null || command == "push_status")) state.firstReport.complete(print)
                },
                onClosed = { state.firstReport.complete(null) },
            )
            mqtt.subscribe(reportTopic)
            mqtt.publish("device/${input.serial}/request", """{"info":{"sequence_id":"0","command":"get_version"}}""".encodeToByteArray())
            mqtt.publish("device/${input.serial}/request", """{"pushing":{"sequence_id":"0","command":"pushall"}}""".encodeToByteArray())
            val report = withTimeoutOrNull(reportTimeoutMs) { state.firstReport.await() } ?: throw GatewayException(
                NO_REPORT,
                "No status for this serial. Check the serial number.",
            )
            // get_version usually answers right after the report; give it a moment, but never block on it.
            var waited = 0
            while (state.version == null && waited < 1_500 && mqtt.isConnected) {
                delay(50)
                waited += 50
            }
            val snapshot = BambuReport.read(report)
            val (product, firmware) = state.version ?: (null to null)
            OrcaLog.i(
                LogWords.PRINTER,
                "probe: ${Redact.serial(input.serial)} answered in ${took()} ms: ${product ?: "model unknown"}, firmware ${firmware ?: "?"}, " +
                    "state ${snapshot.state.name}, developer mode ${snapshot.developerMode ?: "unknown"}",
            )
            Result(
                certificateSha256 = state.fingerprint ?: throw GatewayException(FAILED, "The printer did not present a certificate."),
                model = product ?: BambuModels.fromSerial(input.serial)?.let { "Bambu Lab $it" },
                firmware = firmware,
                state = snapshot.state,
                developerMode = snapshot.developerMode,
            )
        } catch (error: GatewayException) {
            OrcaLog.w(LogWords.PRINTER, "probe: ${Redact.serial(input.serial)} failed after ${took()} ms: ${error.message}")
            throw error
        } catch (error: MqttException) {
            OrcaLog.w(LogWords.PRINTER, "probe: ${Redact.serial(input.serial)} failed after ${took()} ms: ${OrcaLog.describe(error)}")
            throw GatewayException(if (error.connectReturnCode == 4 || error.connectReturnCode == 5) WRONG_CODE else FAILED, error.message.orEmpty())
        } finally {
            mqtt.close()
        }
    }

    private class ProbeState {
        @Volatile
        var fingerprint: String? = null

        @Volatile
        var version: Pair<String?, String?>? = null
        val firstReport = CompletableDeferred<JsonValue.Obj?>()
    }

    private fun readVersion(info: JsonValue.Obj): Pair<String?, String?>? {
        if ((info.fields["command"] as? JsonValue.Str)?.value != "get_version") return null
        val modules = (info.fields["module"] as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()
        val ota = modules.firstOrNull { (it.fields["name"] as? JsonValue.Str)?.value == "ota" } ?: return null to null
        return (ota.fields["product_name"] as? JsonValue.Str)?.value to (ota.fields["sw_ver"] as? JsonValue.Str)?.value
    }

    const val WRONG_CODE = "lan_wrong_access_code"
    const val NO_REPORT = "lan_no_report"
    const val FAILED = "lan_connection_failed"
}
