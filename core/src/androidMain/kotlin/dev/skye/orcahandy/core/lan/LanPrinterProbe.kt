package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.GatewayException
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The "Connect" button of the add-printer screen: one short connection that
 * proves the address, serial number, and access code are right before
 * anything is saved, and records the printer's certificate fingerprint so
 * later connections can insist on the same printer.
 */
object LanPrinterProbe {
    data class Result(
        val certificateSha256: String,
        /** For example "Bambu Lab P2S", from the printer itself or the serial prefix. */
        val model: String?,
        val firmware: String?,
        val state: PrinterState,
        /** Whether commands will work: Developer Mode on (true), off (false), or unknown (null). */
        val developerMode: Boolean?,
    )

    /** Opens the socket for a probe; [seen] must receive the certificate fingerprint. Tests use plain sockets. */
    fun interface SocketOpener {
        fun open(form: LanPrinterForm, pinnedSha256: String?, seen: (String) -> Unit): Socket

        companion object {
            val Tls = SocketOpener { form, pinned, seen ->
                PrinterTls.open(form.host, BambuLanTransport.MQTT_PORT, pinned, BambuLanTransport.CONNECT_TIMEOUT_MS, expectedSerial = form.serial, seen = seen)
            }
        }
    }

    /**
     * Connects, checks credentials, and waits up to [reportTimeoutMs] for the first status report.
     *
     * @throws GatewayException with a user-facing message when anything is wrong.
     */
    fun probe(
        form: LanPrinterForm,
        pinnedSha256: String? = null,
        opener: SocketOpener = SocketOpener.Tls,
        reportTimeoutMs: Long = 12_000,
    ): Result {
        val input = form.normalized()
        val fingerprint = AtomicReference<String?>()
        val firstReport = AtomicReference<JsonValue.Obj?>()
        val version = AtomicReference<Pair<String?, String?>?>()
        val reported = CountDownLatch(1)
        val reportTopic = "device/${input.serial}/report"
        val startedAt = System.nanoTime()
        fun took() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        OrcaLog.i(LogWords.PRINTER, "probe: connecting to ${input.host} for ${Redact.serial(input.serial)} (access code ${Redact.presence(input.accessCode)}, pin ${if (pinnedSha256 == null) "none" else "set"})")
        val mqtt = MqttConnection(
            openSocket = { opener.open(input, pinnedSha256) { fingerprint.set(it) } },
            clientId = "orca-mobile-setup",
            username = BambuLanTransport.MQTT_USERNAME,
            password = input.accessCode.toByteArray(Charsets.UTF_8),
            keepAliveSeconds = BambuLanTransport.KEEP_ALIVE_SECONDS,
        )
        try {
            mqtt.connect(
                onMessage = { topic, payload ->
                    if (topic != reportTopic) return@connect
                    val message = runCatching {
                        StrictJsonParser.parse(String(payload, Charsets.UTF_8), maxDepth = 64) as? JsonValue.Obj
                    }.logFailure(LogWords.PRINTER, "probe: reading a report").getOrNull() ?: return@connect
                    val info = message.fields["info"] as? JsonValue.Obj
                    if (info != null) version.set(readVersion(info))
                    val print = message.fields["print"] as? JsonValue.Obj
                    val command = (print?.fields?.get("command") as? JsonValue.Str)?.value
                    if (print != null && (command == null || command == "push_status") && firstReport.compareAndSet(null, print)) {
                        reported.countDown()
                    }
                },
                onClosed = { reported.countDown() },
            )
            mqtt.subscribe(reportTopic)
            mqtt.publish("device/${input.serial}/request", """{"info":{"sequence_id":"0","command":"get_version"}}""".toByteArray())
            mqtt.publish("device/${input.serial}/request", """{"pushing":{"sequence_id":"0","command":"pushall"}}""".toByteArray())
            reported.await(reportTimeoutMs, TimeUnit.MILLISECONDS)
            val report = firstReport.get() ?: throw GatewayException(
                NO_REPORT,
                "No status for this serial. Check the serial number.",
            )
            // get_version usually answers right after the report; give it a moment, but never block on it.
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_500)
            while (version.get() == null && System.nanoTime() < deadline && mqtt.isConnected) Thread.sleep(50)
            val snapshot = BambuReport.read(report)
            val (product, firmware) = version.get() ?: (null to null)
            OrcaLog.i(
                LogWords.PRINTER,
                "probe: ${Redact.serial(input.serial)} answered in ${took()} ms: ${product ?: "model unknown"}, firmware ${firmware ?: "?"}, " +
                    "state ${snapshot.state.name}, developer mode ${snapshot.developerMode ?: "unknown"}",
            )
            return Result(
                certificateSha256 = fingerprint.get() ?: throw GatewayException(FAILED, "The printer did not present a certificate."),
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
