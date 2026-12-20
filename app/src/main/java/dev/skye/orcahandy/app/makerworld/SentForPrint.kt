package dev.skye.orcahandy.app.makerworld

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The phone file behind each file sent to a printer from here, so a print that starts can be traced to its MakerWorld model. */
object SentForPrint {
    private val files = ConcurrentHashMap<String, File>()

    fun remember(printerId: String, printerPath: String, local: File) {
        if (files.size > 200) files.clear()
        files["$printerId|$printerPath"] = local
    }

    fun of(printerId: String, printerPath: String): File? = files["$printerId|$printerPath"]?.takeIf { it.isFile }
}
