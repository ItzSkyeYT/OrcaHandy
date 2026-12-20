// The one type of Android's BambuLanTransport the Start print screen names; the iOS container fills it from the
// shared LanTransport.
package dev.skye.orcahandy.core.lan

class BambuLanTransport private constructor() {
    class FileInfo(val details: PrintFileDetails, val pictures: Map<Int, ByteArray>)

    companion object {
        const val DEVELOPER_MODE_NOTE = LanTransport.DEVELOPER_MODE_NOTE
    }
}
