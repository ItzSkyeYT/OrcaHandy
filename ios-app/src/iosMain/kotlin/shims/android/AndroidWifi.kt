// android.net.wifi.WifiManager: Android needs a multicast lock to hear printers announce themselves; iOS doesn't.
package android.net.wifi

class WifiManager {
    inner class MulticastLock {
        fun setReferenceCounted(@Suppress("UNUSED_PARAMETER") counted: Boolean) = Unit
        fun acquire() = Unit
        fun release() = Unit
    }

    fun createMulticastLock(@Suppress("UNUSED_PARAMETER") tag: String): MulticastLock = MulticastLock()
}
