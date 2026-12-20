package dev.skye.orcahandy.core

/**
 * A gateway operation could not be completed. [code] is a stable machine code;
 * the message is safe to show to the user and never contains secrets or raw
 * vendor payloads.
 */
open class GatewayException(val code: String, message: String) : Exception(message)

/**
 * Contract-level sanity ranges for typed temperature commands.
 *
 * These are not per-model safety limits: they only stop values that no
 * supported printer accepts from ever reaching an adapter. Per-model limits
 * arrive with capability checks. Zero means "heater off".
 */
object CommandLimits {
    val NOZZLE_CELSIUS: IntRange = 0..350
    val BED_CELSIUS: IntRange = 0..120
    val FAN_PERCENT: IntRange = 0..100
    val SPEED_LEVEL: IntRange = 1..4
}

/** Returns a user-facing reason this command must not be sent, or null when it is acceptable. */
fun PrinterCommand.validationProblem(): String? = when (this) {
    is PrinterCommand.SetNozzleTemperature ->
        if (celsius in CommandLimits.NOZZLE_CELSIUS) {
            null
        } else {
            "Nozzle temperature must be between ${CommandLimits.NOZZLE_CELSIUS.first} and " +
                "${CommandLimits.NOZZLE_CELSIUS.last} °C."
        }
    is PrinterCommand.SetBedTemperature ->
        if (celsius in CommandLimits.BED_CELSIUS) {
            null
        } else {
            "Bed temperature must be between ${CommandLimits.BED_CELSIUS.first} and " +
                "${CommandLimits.BED_CELSIUS.last} °C."
        }
    is PrinterCommand.SetFan -> when {
        fanId !in FanIds.RANGE -> "That fan isn't one this app knows."
        percent !in CommandLimits.FAN_PERCENT -> "Fan speed must be between 0 and 100 %."
        else -> null
    }
    is PrinterCommand.SetSpeed ->
        if (level in CommandLimits.SPEED_LEVEL) null else "Print speed must be silent, standard, sport or ludicrous."
    is PrinterCommand.SetAirduct -> if (mode in 0..15) null else "Unknown mode."
    is PrinterCommand.Pause, is PrinterCommand.Resume, is PrinterCommand.Stop, is PrinterCommand.SetLight, is PrinterCommand.SetVideoRecording -> null
    is PrinterCommand.Motion -> boundsProblem()
    is FilamentCommand -> validationProblem()
}

/** True when this mode may upload the model to Bambu's cloud, including LAN_FIRST's fallback. */
val CloudPrintMode.mayUploadToCloud: Boolean
    get() = this != CloudPrintMode.LAN_ONLY

/**
 * Returns a user-facing reason this print must not be sent yet, or null.
 *
 * Any mode that may upload the model (CLOUD_ONLY, and LAN_FIRST because it can
 * fall back to the cloud) needs explicit consent first, so privacy mode is
 * always visible before a model leaves the phone. A file already on the
 * printer's storage never goes anywhere, so it needs none (13 Dec: Android's
 * Start print sends those as LAN_FIRST without consent, and they were refused).
 */
fun PrintRequest.cloudConsentProblem(): String? =
    if (file.source != JobSource.PRINTER_STORAGE && cloudMode.mayUploadToCloud && !confirmUploadToCloud) {
        "Confirm the cloud upload before sending this print."
    } else {
        null
    }
