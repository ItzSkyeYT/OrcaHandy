package dev.skye.orcahandy.cam

import android.util.Log
import dev.skye.orcahandy.core.lan.BambuFileChannel
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.PrinterFile
import dev.skye.orcahandy.core.lan.PrinterTls
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * The printer's own timelapse of a print, copied to the Cam at home: read from its file service on the home network
 * with the address and access code OrcaHandy handed over ([CamPrinterWatch]), then listed with the Cam's own videos, so
 * the main phone gets it even away.
 * The printer makes it after the print: looked for every minute, [WAIT_MS] at most.
 */
internal object CamPrinterVideo {
    private const val TAG = "CamPrinterVideo"
    const val WAIT_MS = 10 * 60_000L
    private const val EVERY_MS = 60_000L
    private const val CONNECT_TIMEOUT_MS = 10_000

    /** The print's video copied to [output]: its name on the printer, or null when none came. */
    fun fetch(
        config: LanPrinterConfig?, from: Long, to: Long, output: File,
        sleep: (Long) -> Unit = Thread::sleep, clock: () -> Long = System::currentTimeMillis,
    ): String? {
        if (config == null) return null.also { Log.i(TAG, "no printer handed over: no printer video") }
        val channel = BambuFileChannel(
            { PrinterTls.open(config.host, BambuFileChannel.PORT, config.certificateSha256, CONNECT_TIMEOUT_MS, expectedSerial = config.serial) },
            config.accessCode,
        )
        val until = clock() + WAIT_MS
        var tries = 0
        while (true) {
            tries++
            val files = runCatching { channel.listTimelapses() }
                .onFailure { Log.w(TAG, "listing the printer's videos: ${it.javaClass.simpleName}") }.getOrNull()
            val found = files?.let { pick(it, from, to) }
            if (found != null) {
                val bytes = runCatching { output.outputStream().use { channel.download(found.path, it) } }
                    .onFailure { Log.w(TAG, "copying the printer's video: ${it.javaClass.simpleName}") }.getOrNull()
                if (bytes != null && bytes > 0 && (found.sizeBytes == null || found.sizeBytes == bytes)) {
                    Log.i(TAG, "the printer's video copied: $bytes bytes (try $tries)")
                    return found.name
                }
                Log.w(TAG, "the printer's video came incomplete ($bytes of ${found.sizeBytes} bytes)")
            } else if (files != null) {
                Log.i(TAG, "the printer's video isn't there yet (try $tries; ${files.size} on the printer)")
            }
            if (clock() + EVERY_MS > until) break
            sleep(EVERY_MS)
        }
        Log.w(TAG, "no printer video after $tries tries")
        return null
    }

    /** The print's video among the printer's: the earliest that began from [from] to [to], by its name's time. */
    internal fun pick(files: List<PrinterFile>, from: Long, to: Long): PrinterFile? =
        files.mapNotNull { f -> beganAt(f.name)?.let { f to it } }.filter { (_, began) -> began in from..to }.minByOrNull { it.second }?.first

    private val NAME = Regex("""(\d{4})-(\d\d)-(\d\d)_(\d\d)-(\d\d)-(\d\d)""")

    /** When a printer's video began, by its name ("video_2026-12-19_13-45-00.mp4"): the printer's clock is China's time. */
    internal fun beganAt(name: String): Long? = NAME.find(name)?.destructured?.let { (y, mo, d, h, mi, s) ->
        Calendar.getInstance(TimeZone.getTimeZone("GMT+08:00")).apply {
            clear()
            set(y.toInt(), mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt())
        }.timeInMillis
    }
}
