package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.ListenerList
import dev.skye.orcahandy.core.epochMillisNow
import dev.skye.orcahandy.core.LockedMap
import dev.skye.orcahandy.core.CommandResult
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentPlanner
import dev.skye.orcahandy.core.forPrinter
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.PrintRequest
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.GatewayEvent
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterGateway
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterSummary
import dev.skye.orcahandy.core.isMotion
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.lan.BambuMotion
import dev.skye.orcahandy.core.motionProblem
import dev.skye.orcahandy.core.validationProblem
import dev.skye.orcahandy.core.cloudConsentProblem
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.GatewayException
import dev.skye.orcahandy.core.lan.BambuFileFrames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/**
 * Pairs each printer added on the local network with the same printer on the
 * signed-in Bambu account (matched by serial, [serialOf] and [localIdOf]).
 *
 * Signed controls: a printer in cloud mode with Developer Mode off refuses
 * unsigned commands, so the local-network backend reports its controls as
 * unavailable. When the printer is on the account, this decorator shows the
 * controls as available and sends them through the plugin, which signs them.
 * Commands go over the local network only once its status has said they work
 * there (Developer Mode on) and while it reaches the printer. While that is
 * unknown, for example right after the printer wakes up and reconnects, they
 * are signed: an unsigned command would be silently ignored.
 *
 * Away from home: the account's copy of the printer (its "twin") never shows
 * as a printer of its own, but while the local network cannot reach the
 * printer and the account can, the twin's status stands in for the local one,
 * under the local printer's id and marked [PrinterStatus.viaCloud], as Bambu
 * Handy does. Back on the local network, the local status wins again.
 *
 * Everything else passes through to [inner] unchanged.
 */
class SignedControlRouter(
    private val inner: PrinterGateway,
    private val plugin: CloudPlugin,
    private val serialOf: (PrinterId) -> String?,
    /** The local-network printer with this account serial, if any (the other way round from [serialOf]). */
    private val localIdOf: (String) -> PrinterId? = { null },
    /** Where a local-network printer is (its address and access code), so signed commands can go over the local network. */
    private val localTargetOf: (PrinterId) -> LocalTarget? = { null },
    /** Longer than the plugin's whole send chain (BambuCloud gives up resending after 11 s), so its own answer arrives. */
    private val commandTimeoutMs: Long = 15_000,
    private val clock: () -> Long = ::epochMillisNow,
) : PrinterGateway by inner, AutoCloseable {
    private val listeners = ListenerList<(GatewayEvent) -> Unit>()

    /** The last status and summary from [inner] of each local printer as they were, before any rewriting. */
    private val lastRaw = LockedMap<PrinterId, PrinterStatus>()
    private val lastSummary = LockedMap<PrinterId, PrinterSummary>()

    /** The account twin's last status and summary, keyed by the local printer's id. */
    private val twinStatus = LockedMap<PrinterId, PrinterStatus>()
    private val twinSummary = LockedMap<PrinterId, PrinterSummary>()

    /**
     * A printer's files. A home-network printer that can't be reached there (away from home) and is on the account too:
     * its list through Bambu's tunnel, as an account printer's comes. When its home link has already failed, the
     * tunnel goes first instead of after the home network's connect timeout; the home network is still tried when
     * the tunnel can't open. At home (the link up) the tunnel is never asked, whatever the home network answers: a
     * refusal there (a model whose files can't be browsed, a busy printer) is the answer. The home network's problem
     * stands when neither works.
     */
    override suspend fun listFiles(printerId: PrinterId): List<JobFile> {
        val serial = serialOf(printerId)
            ?.takeIf { s -> plugin.signedIn && plugin.printers().any { it.serial.equals(s, ignoreCase = true) } }
        val homeDown = homeLinkDown(printerId)
        if (serial != null && homeDown) {
            tunnelFiles(serial)?.let { files ->
                OrcaLog.i(LogWords.PRINTER, "files: ${Redact.serial(serial)}'s list came through Bambu Cloud first (the home link is down)")
                return files
            }
        }
        try {
            return inner.listFiles(printerId)
        } catch (home: GatewayException) {
            // Through the tunnel only when the home link is down by now (the phone just left home), never at home.
            if (serial == null || !homeLinkDown(printerId)) throw home
            // Neither way: why Bambu's didn't open says more than the home network's timeout, for someone who isn't home.
            val files = (if (homeDown) null else tunnelFiles(serial))
                ?: throw plugin.printerFilesWhy(serial)?.let { why -> GatewayException(home.code, why) } ?: home
            OrcaLog.i(LogWords.PRINTER, "files: ${Redact.serial(serial)}'s list came through Bambu Cloud (the home network: ${home.message})")
            return files
        }
    }

    /**
     * Whether this printer's home-network link has already failed (reconnecting or given up), as last reported. From
     * the printer's summary: a reconnect announces itself there at once, while its status keeps the failure until the
     * printer's first report.
     */
    fun homeLinkDown(printerId: PrinterId): Boolean =
        lastSummary[printerId]?.connection.let { it == ConnectionState.RECONNECTING || it == ConnectionState.DISCONNECTED }

    private suspend fun tunnelFiles(serial: String): List<JobFile>? = withContext(Dispatchers.IO) {
        runCatching { plugin.withPrinterFiles(serial) { channel -> BambuFileFrames.distinctCopies(channel.listModels()) } }
            .onFailure { OrcaLog.w(LogWords.PRINTER, "files: ${Redact.serial(serial)} through Bambu Cloud failed: ${OrcaLog.describe(it)}") }
            .getOrNull()
    }?.map { JobFile(it.path, it.name, it.sizeBytes, JobSource.PRINTER_STORAGE) }

    private val innerSubscription = inner.observe(::onInner)
    private val pluginSubscription = plugin.addListener(object : CloudPlugin.Listener {
        // Signing in or out changes what the controls can do: say so at once.
        override fun onAccountChanged() {
            OrcaLog.i(LogWords.PRINTER, "signed controls: account changed (signed in ${plugin.signedIn}, ${plugin.printers().size} printer(s) on it)")
            pruneTwins()
            lastRaw.keys.forEach { id -> current(id)?.let { emit(GatewayEvent.StatusChanged(it)) } }
            lastSummary.values.forEach { emit(GatewayEvent.PrinterChanged(summaryOf(it))) }
        }
    })

    override fun observe(listener: (GatewayEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override suspend fun listPrinters(): List<PrinterSummary> {
        // Twins first, wherever the list has them, so each local printer sees its twin's news.
        val (twins, locals) = inner.listPrinters().partition { localOfTwin(it.id) != null }
        twins.forEach { twin -> localOfTwin(twin.id)?.let { twinSummary[it] = twin } }
        return locals.map { printer ->
            lastSummary[printer.id] = printer
            summaryOf(printer)
        }
    }

    override suspend fun send(command: PrinterCommand): CommandResult {
        val id = command.printerId
        val serial = signedRoute(id)
        val raw = lastRaw[id]
        val localWorks = raw?.controlsAvailable == true && raw.connection == ConnectionState.CONNECTED
        if (serial == null || localWorks) return inner.send(command)
        command.validationProblem()?.let {
            OrcaLog.w(LogWords.PRINTER, "signed controls: ${command::class.simpleName} for ${Redact.serial(serial)} refused: $it")
            return CommandResult(accepted = false, message = it)
        }
        if (command.isMotion) {
            // Checked against what the screens show (the local report, or the twin's away from home):
            // nothing moves during a print or before the printer has said what it is doing.
            val status = current(id) ?: return CommandResult(accepted = false, message = "The printer hasn't reported yet.")
            command.motionProblem(status.state, status.nozzleCelsius)?.let { return CommandResult(accepted = false, message = it) }
        }
        val airduct = raw?.airduct == true || twinStatus[id]?.airduct == true
        val bedSlinger = BambuMotion.isBedSlinger(serial, lastSummary[id]?.model ?: twinSummary[id]?.model)
        // At home, controls go over the local network (quicker, and they stay in the house);
        // away, through the cloud. The plugin signs them either way.
        val local = if (raw?.connection == ConnectionState.CONNECTED) localTargetOf(id) else null
        val cloudCommand = when (command) {
            // Away from home the account's copy plans it from its own report, whose real age it knows.
            is FilamentCommand -> if (raw?.connection != ConnectionState.CONNECTED) {
                return inner.send(command.forPrinter(PrinterId(CloudIds.printerId(serial))))
            } else {
                // At home: planned from the local report, exactly as the backends do it; the connection keeps it current.
                val said = current(id)
                val age = said?.let { clock() - it.observedAtEpochMs }
                when (val plan = FilamentPlanner.plan(command, said?.state ?: PrinterState.UNKNOWN, said?.filament, age)) {
                    is FilamentPlanner.Plan.Refuse -> return CommandResult(accepted = false, message = plan.message)
                    is FilamentPlanner.Plan.Send -> CloudCommand(plan.type, filament = plan.params)
                }
            }
            else -> command.toCloudCommand(airduct, bedSlinger)
        }
        val started = clock()
        OrcaLog.i(
            LogWords.PRINTER,
            "signed controls: ${cloudCommand.type} for ${Redact.serial(serial)} through the plugin, ${if (local != null) "over the local network" else "through Bambu Cloud"} " +
                "(local controls ${raw?.controlsAvailable ?: "unknown"}, local link ${raw?.connection?.name ?: "none"})",
        )
        val result = withTimeoutOrNull(commandTimeoutMs) {
            suspendCancellableCoroutine { continuation ->
                plugin.sendCommand(serial, cloudCommand, local) { result ->
                    if (continuation.isActive) {
                        continuation.resume(
                            CommandResult(accepted = result.accepted, message = result.message, confirmed = result.accepted && result.confirmed),
                        )
                    }
                }
            }
        }
        if (result == null) {
            OrcaLog.w(LogWords.PRINTER, "signed controls: ${cloudCommand.type} for ${Redact.serial(serial)}: no answer in ${clock() - started} ms, reporting it as sent")
        } else {
            val line = "signed controls: ${cloudCommand.type} for ${Redact.serial(serial)}: ${if (result.accepted) "accepted" else "refused"}, confirmed ${result.confirmed}, ${clock() - started} ms, \"${result.message}\""
            if (result.accepted) OrcaLog.i(LogWords.PRINTER, line) else OrcaLog.w(LogWords.PRINTER, line)
        }
        return result ?: CommandResult(accepted = true, message = "Sent to the printer.")
    }

    /**
     * Printing a file already on the printer (experimental, off unless turned on): signed through the plugin
     * like the controls (`print_file`, plugin-host's project_file), or over the local network once it has
     * said commands work there. Anything else passes through.
     */
    /** [submitPrint] for a file on the phone: the plugin's start_print, which uploads it to Bambu Cloud first. */
    private suspend fun phonePrint(serial: String, request: PrintRequest): CommandResult {
        // A whole model goes up to Bambu Cloud: only when the print setup asked (its "Upload and print").
        request.cloudConsentProblem()?.let {
            OrcaLog.w(LogWords.PRINT, "start via Bambu Cloud (file on the phone) refused before sending: $it")
            return CommandResult(accepted = false, message = it)
        }
        val started = clock()
        val print = StoragePrint(
            path = request.file.id,
            taskName = request.file.name.removeSuffix(".3mf").removeSuffix(".gcode"),
            plate = request.plate,
            mapping = request.mapping,
            useAms = request.useAms,
            bedLeveling = request.bedLeveling,
            flowCalibration = request.flowCalibration,
            timelapse = request.timelapse,
        )
        val result = withTimeoutOrNull(PHONE_PRINT_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                plugin.startPhonePrint(serial, print) { result ->
                    if (continuation.isActive) {
                        continuation.resume(CommandResult(accepted = result.accepted, message = result.message, confirmed = result.accepted && result.confirmed))
                    }
                }
            }
        }
        logStartResult("Bambu Cloud (file on the phone, plugin start_print)", serial, result, started, PHONE_PRINT_TIMEOUT_MS)
        return result ?: CommandResult(accepted = true, message = PHONE_PRINT_UNCONFIRMED)
    }

    override suspend fun submitPrint(request: PrintRequest): CommandResult {
        val id = request.printerId
        val serial = signedRoute(id)
        val raw = lastRaw[id]
        val localWorks = raw?.controlsAvailable == true && raw.connection == ConnectionState.CONNECTED
        // A file still on the phone (the printer was out of its reach when the print was set up): through Bambu Cloud.
        if (serial != null && request.file.source == JobSource.PHONE) {
            OrcaLog.i(LogWords.PRINT, "start routed: the file is on the phone and the printer ${Redact.serial(serial)} is on the signed-in account -> Bambu Cloud upload. ${LogWords.request(request)}")
            return phonePrint(serial, request)
        }
        if (serial == null || localWorks || request.file.source != JobSource.PRINTER_STORAGE) {
            val why = when {
                serial == null -> "no signed route (${if (!plugin.signedIn) "not signed in to Bambu" else "this printer isn't on the account"})"
                localWorks -> "the local link works (controls available, connected)"
                else -> "the file is from ${request.file.source.name}, not the printer's storage"
            }
            OrcaLog.i(LogWords.PRINT, "start routed: the gateway's own path, because $why. ${LogWords.request(request)}")
            val startedInner = clock()
            val answer = inner.submitPrint(request)
            logStartResult("the gateway's own path", serial, answer, startedInner, null)
            return answer
        }
        OrcaLog.i(
            LogWords.PRINT,
            "start routed: the file is on the printer ${Redact.serial(serial)} and the local link can't take commands (controls ${raw?.controlsAvailable ?: "unknown"}, " +
                "link ${raw?.connection?.name ?: "none"}) -> plugin start_sdcard_print through Bambu Cloud. ${LogWords.request(request)}",
        )
        val started = clock()
        // As Bambu Studio's file browser: the plugin's start_sdcard_print, which goes through Bambu Cloud
        // (the file stays on the printer; the Start print screen says so).
        val print = StoragePrint(
            path = request.file.id,
            taskName = request.file.name.removeSuffix(".3mf").removeSuffix(".gcode"),
            plate = request.plate,
            mapping = request.mapping,
            useAms = request.useAms,
            bedLeveling = request.bedLeveling,
            flowCalibration = request.flowCalibration,
            timelapse = request.timelapse,
        )
        val result = withTimeoutOrNull(STORAGE_PRINT_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                plugin.startStoragePrint(serial, print) { result ->
                    if (continuation.isActive) {
                        continuation.resume(CommandResult(accepted = result.accepted, message = result.message, confirmed = result.accepted && result.confirmed))
                    }
                }
            }
        }
        logStartResult("Bambu Cloud (file on the printer, plugin start_sdcard_print)", serial, result, started, STORAGE_PRINT_TIMEOUT_MS)
        return result ?: CommandResult(accepted = true, message = "Sent; the printer hasn't confirmed yet.")
    }

    /** How a print start ended: accepted or refused with the words and the time, or no answer in time ([result] null). */
    private fun logStartResult(route: String, serial: String?, result: CommandResult?, started: Long, timeoutMs: Long?) {
        val took = clock() - started
        val who = Redact.serial(serial)
        if (result == null) {
            OrcaLog.w(LogWords.PRINT, "start via $route for $who: no answer in $took ms (limit ${timeoutMs ?: 0} ms), reported as sent but not confirmed")
            return
        }
        val line = "start via $route for $who: ${if (result.accepted) "accepted" else "refused"}, confirmed ${result.confirmed}, $took ms, \"${result.message}\""
        if (result.accepted) OrcaLog.i(LogWords.PRINT, line) else OrcaLog.w(LogWords.PRINT, line)
    }

    override fun close() {
        innerSubscription.close()
        pluginSubscription.close()
        listeners.clear()
    }

    private fun onInner(event: GatewayEvent) {
        when (event) {
            is GatewayEvent.StatusChanged -> {
                val id = event.status.printerId
                val local = localOfTwin(id)
                if (local != null) {
                    twinStatus[local] = event.status
                    // Only while the twin is standing in does its news reach the screens.
                    if (!reachesLocally(local)) {
                        current(local)?.let { emit(GatewayEvent.StatusChanged(it)) }
                        lastSummary[local]?.let { emit(GatewayEvent.PrinterChanged(summaryOf(it))) }
                    }
                } else {
                    lastRaw[id] = event.status
                    current(id)?.let { emit(GatewayEvent.StatusChanged(it)) }
                }
            }
            is GatewayEvent.PrinterChanged -> {
                val id = event.printer.id
                val local = localOfTwin(id)
                if (local != null) {
                    twinSummary[local] = event.printer
                    lastSummary[local]?.let { emit(GatewayEvent.PrinterChanged(summaryOf(it))) }
                } else {
                    lastSummary[id] = event.printer
                    emit(GatewayEvent.PrinterChanged(summaryOf(event.printer)))
                }
            }
            // The twin's own problems are not the local printer's: it has its own.
            is GatewayEvent.GatewayError -> if (event.printerId?.let(::localOfTwin) == null) emit(event)
            else -> emit(event)
        }
    }

    /** The local printer whose account twin [id] is, or null when [id] is no twin. */
    private fun localOfTwin(id: PrinterId): PrinterId? = CloudIds.serialOf(id.value)?.let(localIdOf)

    private fun reachesLocally(id: PrinterId): Boolean = lastRaw[id]?.connection == ConnectionState.CONNECTED

    /** Signed out, or the printer left the account: its twin's last news no longer counts. */
    private fun pruneTwins() {
        val onAccount = if (plugin.signedIn) plugin.printers().map { it.serial }.toSet() else emptySet()
        (twinStatus.keys + twinSummary.keys).forEach { id ->
            if (serialOf(id) !in onAccount) {
                twinStatus.remove(id)
                twinSummary.remove(id)
            }
        }
    }

    /** True when the local network can't reach [id] but its account twin is online. */
    private fun twinStandsIn(id: PrinterId): Boolean {
        if (reachesLocally(id) || !plugin.signedIn) return false
        val twinConnection = twinStatus[id]?.connection ?: twinSummary[id]?.connection
        return twinConnection == ConnectionState.CONNECTED
    }

    /** What the screens should see for local printer [id] now. */
    private fun current(id: PrinterId): PrinterStatus? {
        val twin = twinStatus[id]
        if (twin != null && twinStandsIn(id)) return twin.copy(printerId = id, viaCloud = true)
        return lastRaw[id]?.let(::rewrite)
    }

    private fun summaryOf(printer: PrinterSummary): PrinterSummary {
        if (!twinStandsIn(printer.id)) return printer
        val twin = twinSummary[printer.id]
        return printer.copy(
            connection = ConnectionState.CONNECTED,
            state = twinStatus[printer.id]?.state ?: twin?.state ?: printer.state,
            firmware = printer.firmware ?: twin?.firmware,
        )
    }

    /** The account serial to sign commands for, or null when this printer has no signed route. */
    private fun signedRoute(printerId: PrinterId): String? {
        if (!plugin.signedIn) return null
        val serial = serialOf(printerId) ?: return null
        return serial.takeIf { plugin.printers().any { printer -> printer.serial == serial } }
    }

    private fun rewrite(status: PrinterStatus): PrinterStatus =
        if (status.controlsAvailable == false && signedRoute(status.printerId) != null) {
            status.copy(controlsAvailable = true, controlsNote = null)
        } else {
            status
        }

    private fun emit(event: GatewayEvent) = listeners.forEach { it(event) }

    companion object {
        /** Studio's storage print asks Bambu Cloud for a task first: allow it time. */
        const val STORAGE_PRINT_TIMEOUT_MS = 60_000L
        /** Uploading a whole 3MF through the emulated plugin can take minutes on mobile data. */
        const val PHONE_PRINT_TIMEOUT_MS = 15 * 60_000L
        /** Starts like PrintersViewModel's "not confirmed" messages, so it's shown as one, never as "Print started". */
        const val PHONE_PRINT_UNCONFIRMED = "Sent, but the printer didn't confirm it yet. Check it before retrying."
    }
}
