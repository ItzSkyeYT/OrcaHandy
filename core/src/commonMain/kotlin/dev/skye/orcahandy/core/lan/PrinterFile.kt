package dev.skye.orcahandy.core.lan

/** A file on a printer's storage, as its file service lists it (was BambuFileChannel.PrinterFile). */
data class PrinterFile(val path: String, val name: String, val sizeBytes: Long?, val modifiedEpochSeconds: Long?)
