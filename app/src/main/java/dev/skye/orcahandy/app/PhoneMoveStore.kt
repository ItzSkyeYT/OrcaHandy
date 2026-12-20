package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.PhoneMove
import dev.skye.orcahandy.core.camera.CameraConfigCodec

/**
 * Issue #30: this phone's printers, cameras and settings into a [PhoneMove] file, and another phone's
 * file into this one. Blocking (the password's key takes a moment): call off the main thread.
 */
internal object PhoneMoveStore {
    private const val TAG = "OrcaMove"

    fun export(container: AppContainer, password: CharArray): ByteArray = PhoneMove.export(
        PhoneMove.Contents(
            printers = container.lanPrinters(),
            cameras = CameraConfigCodec.encode(container.cameraStore.config.value),
            settings = container.settings.exportValues(),
            queue = container.printQueue.queue.value.toJson(),
        ),
        password,
    ).also { OrcaLog.i(TAG, "backup: file made (${it.size} bytes)") }

    /**
     * Adds what [file] holds that this phone hasn't got: printers by serial number (the ones here are
     * kept as they are), cameras by id (all of the setup when this phone has none yet), and the settings.
     * The words say what was added. Throws [PhoneMove.CannotOpen].
     */
    fun import(container: AppContainer, file: ByteArray, password: CharArray): String {
        val contents = PhoneMove.import(file, password)
        OrcaLog.i(TAG, "restore: file read (${file.size} bytes), ${contents.printers.size} printer(s), cameras ${if (contents.cameras != null) "in it" else "none"}, queue ${if (contents.queue != null) "in it" else "none"}")
        val here = container.lanPrinters()
        val newPrinters = contents.printers.filter { p -> here.none { it.serial.equals(p.serial, ignoreCase = true) || it.id == p.id } }
        newPrinters.forEach(container::savePrinter)
        // A printer already here under another id: the imported cameras follow it to that id.
        val ids = contents.printers.mapNotNull { p ->
            here.firstOrNull { it.serial.equals(p.serial, ignoreCase = true) && it.id != p.id }?.let { p.id to it.id }
        }.toMap()
        var newCameras = 0
        contents.cameras?.let { json ->
            val decoded = runCatching { CameraConfigCodec.decode(json) }.logFailure(TAG, "restore: reading the cameras").getOrNull() ?: return@let
            val imported = decoded.copy(
                cameras = decoded.cameras.map { c -> c.printerId?.let(ids::get)?.let { c.copy(printerId = it) } ?: c },
                printers = decoded.printers.mapKeys { (key, _) -> ids[key] ?: key },
            )
            container.cameraStore.update { current ->
                if (current.cameras.isEmpty()) {
                    newCameras = imported.cameras.size
                    imported
                } else {
                    val missing = imported.cameras.filter { c -> current.cameras.none { it.id == c.id } }
                    newCameras = missing.size
                    current.copy(cameras = current.cameras + missing)
                }
            }
        }
        container.settings.importValues(contents.settings)
        // The queue: prints for the printers that came with it (their ids, as the cameras), after any already here.
        contents.queue?.let { json ->
            val imported = dev.skye.orcahandy.core.PrintQueue.fromJson(json)
            container.printQueue.update { current ->
                imported.items.map { item -> ids[item.printerId]?.let { item.copy(printerId = it) } ?: item }
                    .fold(current) { queue, item -> queue.add(item) }
            }
        }
        fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"
        OrcaLog.i(TAG, "restore: added ${newPrinters.size} printer(s), $newCameras camera(s), settings imported")
        return "Added ${count(newPrinters.size, "printer", "printers")}, ${count(newCameras, "camera", "cameras")} and the settings." +
            if (contents.printers.size > newPrinters.size) " Existing printers unchanged." else ""
    }
}
