// iOS stand-in for core's androidMain CloudTransport: only its id helpers, which the screens use to tell account
// printers from LAN ones. There are no account printers on iOS (see BambuCloud.kt).
package dev.skye.orcahandy.core.cloud

class CloudTransport private constructor() {
    companion object {
        fun printerId(serial: String): String = CloudIds.printerId(serial)
        fun serialOf(printerId: String): String? = CloudIds.serialOf(printerId)
    }
}
