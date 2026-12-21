package dev.skye.orcahandy.core.cloud

import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList

/** An in-memory Bambu account for the cloud tests. */
class FakeCloudPlugin : CloudPlugin {
    @Volatile
    override var signedIn: Boolean = false
        private set

    @Volatile
    private var printerList: List<CloudPrinter> = emptyList()

    val sent = CopyOnWriteArrayList<Pair<String, CloudCommand>>()

    /** The local-network target given with each command, in order (null: through the cloud). */
    val sentLocal = CopyOnWriteArrayList<LocalTarget?>()
    val storagePrints = CopyOnWriteArrayList<Pair<String, StoragePrint>>()

    override fun startStoragePrint(serial: String, print: StoragePrint, done: (CloudCommandResult) -> Unit) {
        storagePrints += serial to print
        done(CloudCommandResult(accepted = true, message = "Print started", confirmed = true))
    }
    val phonePrints = CopyOnWriteArrayList<Pair<String, StoragePrint>>()

    override fun startPhonePrint(serial: String, print: StoragePrint, done: (CloudCommandResult) -> Unit) {
        phonePrints += serial to print
        done(CloudCommandResult(accepted = true, message = "Print started", confirmed = true))
    }
    var reply: (CloudCommand) -> CloudCommandResult = { CloudCommandResult(accepted = true, message = "Done") }

    /** The printer's file service through the tunnel, by serial; null: it can't be opened (the camera open, signed out). */
    var printerFiles: (String) -> dev.skye.orcahandy.core.lan.TunnelFileChannel? = { null }

    override fun <T> withPrinterFiles(serial: String, waitIfBusy: Boolean, block: (dev.skye.orcahandy.core.lan.TunnelFileChannel) -> T): T? =
        printerFiles(serial)?.let(block)
    var filesWhy: String? = null
    override fun printerFilesWhy(serial: String): String? = filesWhy
    private val listeners = CopyOnWriteArrayList<CloudPlugin.Listener>()

    override fun printers(): List<CloudPrinter> = printerList

    override fun addListener(listener: CloudPlugin.Listener): Closeable {
        listeners += listener
        return Closeable { listeners -= listener }
    }

    override fun sendCommand(serial: String, command: CloudCommand, local: LocalTarget?, done: (CloudCommandResult) -> Unit) {
        sent += serial to command
        sentLocal += local
        done(reply(command))
    }

    val reportRequests = CopyOnWriteArrayList<String>()

    override fun requestReport(serial: String) {
        reportRequests += serial
    }

    fun signIn(vararg printers: CloudPrinter) {
        signedIn = true
        printerList = printers.toList()
        listeners.forEach { it.onAccountChanged() }
    }

    fun signOut() {
        signedIn = false
        printerList = emptyList()
        listeners.forEach { it.onAccountChanged() }
    }

    fun report(serial: String, json: String) = listeners.forEach { it.onReport(serial, json) }
}
