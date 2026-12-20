package dev.skye.orcahandy.app

import android.content.Context
import android.os.Build
import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import dev.skye.orcahandy.core.PrinterRepositoryState
import dev.skye.orcahandy.core.log.logFailure
import java.io.File

/**
 * Issue #29: what to paste into a bug report: the app, the phone, the
 * emulator bundle and Bambu's plugin, Bambu Cloud's state, and each printer's model, connection and
 * firmware. Never a serial number, an address, an access code or anything about the account.
 */
internal object Diagnostics {
    fun text(
        context: Context,
        versionName: String,
        cloudPhase: String,
        state: PrinterRepositoryState,
        cameraKinds: List<String>,
        /** The printer's certificate as Bambu's plugin stands with it, in words (null: nothing to say). */
        certificateOf: (dev.skye.orcahandy.core.PrinterId) -> String? = { null },
        /** Lines about the newer features (motion alerts, Cam timelapses, exact grams), already in words. */
        extra: List<String> = emptyList(),
    ): String {
        val guest = runCatching { context.assets.open("guest/guest.version").bufferedReader().readText().trim().take(12) }
            .logFailure("OrcaDiagnostics", "reading the emulator bundle's version (none in this build?)", dev.skye.orcahandy.core.log.OrcaLog.Level.DEBUG).getOrNull()
        val plugin = runCatching {
            File(context.filesDir, "bambu-plugin/installed.properties").readLines()
                .firstOrNull { it.startsWith("version=") }?.substringAfter('=')
        }.logFailure("OrcaDiagnostics", "reading Bambu's plugin version (not downloaded?)", dev.skye.orcahandy.core.log.OrcaLog.Level.DEBUG).getOrNull()
        val lines = mutableListOf(
            "OrcaHandy $versionName (${context.packageName})",
            "Phone: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}",
            "ABIs: ${Build.SUPPORTED_ABIS.joinToString()}",
            "Emulator bundle: ${guest ?: "none in this build"}",
            "Bambu's plugin: ${plugin ?: "not downloaded"}",
            "Bambu Cloud: $cloudPhase",
        )
        if (state.printers.isEmpty()) lines += "Printers: none"
        state.printers.values.forEachIndexed { index, printer ->
            val status = state.statuses[printer.id]
            lines += "Printer ${index + 1}: ${printer.model ?: "unknown model"}, firmware ${printer.firmware ?: "?"}, " +
                "${(status?.connection ?: printer.connection).name.lowercase()}" +
                (if (status?.viaCloud == true) " (through Bambu Cloud)" else "") +
                ", ${(status?.state ?: printer.state).name.lowercase()}" +
                (status?.alerts?.takeIf { it.isNotEmpty() }?.let { alerts -> ", HMS ${alerts.joinToString { it.code }}" } ?: "") +
                (certificateOf(printer.id)?.let { ", $it" } ?: "")
        }
        lines += if (cameraKinds.isEmpty()) "Extra cameras: none" else "Extra cameras: ${cameraKinds.joinToString()}"
        lines += extra
        return lines.joinToString("\n")
    }

    /** [text] for the app as it is now: Help and about's Diagnostics, and Report a problem. */
    fun ofApp(context: Context, versionName: String, cloudPhase: String, container: AppContainer): String {
        val jobs = dev.skye.orcahandy.app.media.CamTimelapseJobs(context)
        return text(
            context,
            versionName,
            cloudPhase,
            container.repository.snapshot(),
            container.cameraStore.config.value.cameras.map { if (it.isOrcaHandyCam) "OrcaHandy Cam" else it.kind.name.lowercase() },
            certificateOf = { id ->
                // A printer added by IP has its serial on this phone; an account printer's id carries it.
                val serial = container.lanPrinter(id.value)?.serial
                    ?: dev.skye.orcahandy.core.cloud.CloudTransport.serialOf(id.value)
                serial?.let { container.cloud.deviceCertWords(it) }
            },
            extra = listOf(
                "Motion alerts: ${CamAlertService.summary()}",
                container.cameraStore.config.value.cameras.filter { it.isOrcaHandyCam }.let { cams ->
                    if (cams.isEmpty()) "Cams: none"
                    else "Cams: " + cams.joinToString { cam ->
                        // Paired by an older version: no kept pairing code, so no alerts or Cam timelapse.
                        (if (cam.pairing.isNotEmpty()) "pairing code kept" else "pairing code not kept (scan it again)") +
                            (if (cam.printerId != null) ", on a printer" else "")
                    }
                },
                "Cam timelapses: ${jobs.runningCount()} under way, ${jobs.waiting().size} waiting to come home",
                "Exact grams from the print's file (#13): ${container.exactGramsNote ?: "not tried since OrcaHandy started"}",
                "Filament by layer from the print's G-code (#14): ${container.gcodeNote ?: "not tried since OrcaHandy started"}",
            ) + container.repository.snapshot().printers.keys.mapIndexed { index, id ->
                // Whether the firmware says which spool each of the file's filaments uses: #13 needs it.
                val fields = container.cloudReportHints(id.value)?.first ?: container.lanReportFields(id.value)
                val said = when {
                    fields == null -> "no report yet"
                    "mapping" in fields -> "mapping reported"
                    "ams_mapping" in fields -> "ams_mapping reported (older firmware)"
                    else -> "no filament mapping in its report (it may come only during a print)"
                }
                "Printer ${index + 1} report: $said"
            },
        )
    }
}
