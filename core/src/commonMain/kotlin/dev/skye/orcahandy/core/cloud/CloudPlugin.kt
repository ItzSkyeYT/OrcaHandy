package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentParams
import dev.skye.orcahandy.core.FilamentPlanner
import dev.skye.orcahandy.core.FilamentWire
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.optionBits
import dev.skye.orcahandy.core.lan.BambuMotion

/**
 * The signed-in Bambu account, as seen through Bambu's official network
 * plugin running in the app. The app implements this
 * around plugin-host; core uses it for the cloud backend ([CloudTransport])
 * and for signed controls of local-network printers ([SignedControlRouter]).
 *
 * Nothing here carries secrets: no tokens, no access codes, no raw payloads.
 */
/** Where a printer is on the local network, for the plugin's own local session. The access code is never printed. */
data class LocalTarget(val host: String, val accessCode: String) {
    override fun toString(): String = "LocalTarget($host)"
}

interface CloudPlugin {
    /** True once signed in to Bambu Cloud through the plugin. */
    val signedIn: Boolean

    /** The account's printers (empty when signed out). */
    fun printers(): List<CloudPrinter>

    fun addListener(listener: Listener): AutoCloseable

    /**
     * Sends one typed command, signed by the plugin. With [local] (the phone
     * reaches the printer at home) it goes over the local network, quicker and
     * without leaving the house, and through Bambu Cloud only if the printer
     * does not answer there; without it, through Bambu Cloud. [done] is called
     * exactly once, on any thread: with the printer's answer, or with "sent"
     * when the printer did not answer in time.
     */
    fun sendCommand(serial: String, command: CloudCommand, local: LocalTarget? = null, done: (CloudCommandResult) -> Unit)

    /** Asks the printer for a fresh full report (it arrives through [Listener.onReport]). */
    fun requestReport(serial: String) {}

    /**
     * Starts a print of a file already on the printer the way Bambu Studio's file browser does (the
     * plugin's start_sdcard_print, through Bambu Cloud). [done] is called exactly once, on any thread.
     */
    fun startStoragePrint(serial: String, print: StoragePrint, done: (CloudCommandResult) -> Unit) {
        done(CloudCommandResult(accepted = false, message = "Starting prints isn't available here."))
    }

    /**
     * Prints a sliced file from the phone when the printer is out of the phone's reach (away from home): the plugin's
     * start_print uploads it to Bambu Cloud and the printer fetches it, as Bambu Studio does ([StoragePrint.path] is
     * the phone's own file). [done] is called exactly once, on any thread.
     */
    fun startPhonePrint(serial: String, print: StoragePrint, done: (CloudCommandResult) -> Unit) {
        done(CloudCommandResult(accepted = false, message = "Printing from this phone through Bambu Cloud isn't available here."))
    }

    /**
     * [block] with the printer's file service through Bambu's tunnel, as Bambu Studio browses a printer away from home;
     * null when it can't be opened (signed out, the camera open, Bambu refusing). Blocking: off the main thread.
     * A printer still busy with a viewer that just left gives null at once, unless [waitIfBusy] (background work that
     * can wait that window out; a list or an open on screen shouldn't hold the tunnel for it).
     */
    fun <T> withPrinterFiles(serial: String, waitIfBusy: Boolean = false, block: (dev.skye.orcahandy.core.lan.TunnelFileChannel) -> T): T? = null

    /** Why [withPrinterFiles] can't open right now, in a few words for the screen; null when there's nothing to add. */
    fun printerFilesWhy(serial: String): String? = null

    interface Listener {
        /** Signed in or out, or the printer list changed. */
        fun onAccountChanged() {}

        /**
         * A status report from one printer: an allow-listed JSON object with
         * the printer's own field names, a delta to merge into what came before.
         */
        fun onReport(serial: String, reportJson: String) {}
    }
}

data class CloudPrinter(
    /** The printer's serial number. Personal data: never log it or show it in full. */
    val serial: String,
    val name: String,
    /** Bambu's product name, for example "P2S". */
    val model: String?,
    val online: Boolean,
    /** The printer's firmware ("01.03.00.00"), once it has answered get_version; null before. */
    val firmware: String? = null,
)

/**
 * A gateway v1 command type (`pause`, `resume`, `stop`, `set_nozzle_temperature`, `set_bed_temperature`,
 * `set_light`, `set_fan`, `set_speed`, `move`, `home`, `extrude`) and its typed values.
 */
/** A print of a file on the printer: its path there, the plate, the spools and the options. */
data class StoragePrint(
    val path: String,
    val taskName: String,
    val plate: Int,
    val mapping: dev.skye.orcahandy.core.PrintMapping?,
    val useAms: Boolean,
    val bedLeveling: Boolean,
    val flowCalibration: Boolean,
    val timelapse: Boolean,
)

data class CloudCommand(
    val type: String,
    val celsius: Int? = null,
    val on: Boolean? = null,
    /** Bambu's fan id ([dev.skye.orcahandy.core.FanIds]), with [percent], for `set_fan`. */
    val fanId: Int? = null,
    val percent: Int? = null,
    /** For `set_fan`: true on printers with an air duct, which take Bambu's `set_fan` rather than `M106`. */
    val airduct: Boolean? = null,
    /** 1 to 4, for `set_speed`. */
    val level: Int? = null,
    /** For `set_airduct`: the printer's own mode id (cooling, heating...). */
    val mode: Int? = null,
    /** "X", "Y" or "Z", for `move`. */
    val axis: String? = null,
    /**
     * For `move`: ±1 or ±10, as the printer itself is sent it (Y and Z already
     * flipped on bed-slingers). For `extrude`: ±10, positive pushes filament.
     */
    val millimetres: Int? = null,
    /** For the filament commands: their fields, resolved from the printer's report ([dev.skye.orcahandy.core.FilamentPlanner]). */
    val filament: FilamentParams? = null,
    /** For `calibrate`: Bambu's option bits ([dev.skye.orcahandy.core.CalibrationOptions]). */
    val calibration: Int? = null,
) {
    /**
     * Moves, homing, the extruder, loads and unloads are never sent twice: other
     * commands set a value and can go again when the printer doesn't answer, but a
     * resent move moves twice and a resent load starts a second filament change.
     * They go now or not at all ([SendOnceTiming]).
     */
    val sendOnce: Boolean get() = type in SEND_ONCE_TYPES

    /** A move, homing or extrusion: the commands plugin-host checks against the printer's state itself. */
    val isMotion: Boolean get() = type in MOTION_TYPES

    companion object {
        private val MOTION_TYPES = setOf("move", "home", "extrude", "calibrate")
        // A print start goes once too: sent twice, the second could start the next print over the first.
        private val SEND_ONCE_TYPES = MOTION_TYPES + setOf(FilamentPlanner.LOAD, FilamentPlanner.UNLOAD)
    }
}

/** [confirmed]: the printer itself answered (not just "sent"); see [dev.skye.orcahandy.core.CommandResult.confirmed]. */
data class CloudCommandResult(val accepted: Boolean, val message: String, val confirmed: Boolean = false)

/**
 * [airduct]: the printer lists its own fans (see [dev.skye.orcahandy.core.PrinterStatus.airduct]).
 * [bedSlinger]: an A1-style printer, where moves on Y and Z are flipped as Bambu Studio does.
 */
fun PrinterCommand.toCloudCommand(airduct: Boolean = false, bedSlinger: Boolean = false): CloudCommand = when (this) {
    is PrinterCommand.Pause -> CloudCommand("pause")
    is PrinterCommand.Resume -> CloudCommand("resume")
    is PrinterCommand.Stop -> CloudCommand("stop")
    is PrinterCommand.SetNozzleTemperature -> CloudCommand("set_nozzle_temperature", celsius)
    is PrinterCommand.SetBedTemperature -> CloudCommand("set_bed_temperature", celsius)
    is PrinterCommand.SetLight -> CloudCommand("set_light", on = on)
    is PrinterCommand.SetVideoRecording -> CloudCommand("set_video_recording", on = on)
    is PrinterCommand.SetFan -> CloudCommand("set_fan", fanId = fanId, percent = percent, airduct = airduct)
    is PrinterCommand.SetSpeed -> CloudCommand("set_speed", level = level)
    is PrinterCommand.SetAirduct -> CloudCommand("set_airduct", mode = mode)
    is PrinterCommand.Motion -> motionCloudCommand(bedSlinger)
    // Without the printer's report this lacks its fields, and plugin-host refuses it: callers plan it first (FilamentPlanner).
    is FilamentCommand -> CloudCommand(FilamentWire.requestType(this))
}

/** A move (Y and Z flipped on bed-slingers, as Bambu Studio does), home or extrusion, for plugin-host. */
private fun PrinterCommand.Motion.motionCloudCommand(bedSlinger: Boolean): CloudCommand = when (this) {
    is PrinterCommand.Move ->
        CloudCommand("move", axis = axis.name, millimetres = BambuMotion.printerMillimetres(axis, millimetres, bedSlinger))
    is PrinterCommand.Home -> CloudCommand("home")
    is PrinterCommand.Extrude -> CloudCommand("extrude", millimetres = millimetres)
    is PrinterCommand.Calibrate -> CloudCommand("calibrate", calibration = optionBits)
}
