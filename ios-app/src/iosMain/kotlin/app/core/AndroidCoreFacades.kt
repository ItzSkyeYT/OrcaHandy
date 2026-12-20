// iOS versions of the few androidMain core classes Android's screens name: the setup probe and TLS helpers (on the
// shared LanProbe and Apple's Network framework) and printer discovery (POSIX UDP sockets). (OrcaHandy on iOS.)
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.net.AppleNetworkConnection
import dev.skye.orcahandy.core.net.PrinterTlsCheck
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import platform.posix.AF_INET
import platform.posix.INADDR_ANY
import platform.posix.IPPROTO_IP
import platform.posix.IP_ADD_MEMBERSHIP
import platform.posix.SOCK_DGRAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.SO_REUSEPORT
import platform.posix.bind
import platform.posix.close
import platform.posix.ip_mreq
import platform.posix.recvfrom
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval

/** Android's LanPrinterProbe, on iOS: the shared [LanProbe] over Apple's Network framework. Blocking. */
object LanPrinterProbe {
    data class Result(
        val certificateSha256: String,
        val model: String?,
        val firmware: String?,
        val state: PrinterState,
        val developerMode: Boolean?,
    )

    private val opener = LanProbe.Opener { form, pinned, seen ->
        AppleNetworkConnection.open(form.host, LanTransport.MQTT_PORT, LanTransport.CONNECT_TIMEOUT_MS, PrinterTlsCheck(pinned, form.serial, seen))
    }

    fun probe(form: LanPrinterForm, pinnedSha256: String? = null, reportTimeoutMs: Long = 12_000): Result = runBlocking {
        LanProbe.probe(form, opener, pinnedSha256, reportTimeoutMs).let { Result(it.certificateSha256, it.model, it.firmware, it.state, it.developerMode) }
    }

    const val WRONG_CODE = LanProbe.WRONG_CODE
    const val NO_REPORT = LanProbe.NO_REPORT
    const val FAILED = LanProbe.FAILED
}

/** Android's PrinterTls constants and display helper. */
object PrinterTls {
    const val IDENTITY_CHANGED = PrinterIdentity.IDENTITY_CHANGED
    const val SERIAL_MISMATCH = PrinterIdentity.SERIAL_MISMATCH
    fun displayFingerprint(hex: String): String = hex.chunked(4).joinToString(" ")
}

/** Bambu printers' SSDP announcements (as Android's BambuDiscovery), on POSIX UDP sockets. */
object BambuDiscovery {
    val PORTS = listOf(2021, 1990)
    private const val GROUP = "239.255.255.250"

    fun parse(text: String, from: String? = null): FoundPrinter? = BambuAnnouncements.parse(text, from)

    fun listen(ports: List<Int> = PORTS, onFound: (FoundPrinter) -> Unit): AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sockets = ports.mapNotNull(::openSocket)
        sockets.forEach { fd ->
            scope.launch {
                val buffer = ByteArray(2_048)
                while (isActive) {
                    val (count, from) = memScoped {
                        val address = alloc<sockaddr_in>()
                        val length = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
                        val n = buffer.usePinned { recvfrom(fd, it.addressOf(0), buffer.size.convert(), 0, address.ptr.reinterpret(), length.ptr) }
                        val a = address.sin_addr.s_addr.toLong()
                        n.toInt() to "${a and 0xFF}.${(a shr 8) and 0xFF}.${(a shr 16) and 0xFF}.${(a shr 24) and 0xFF}"
                    }
                    if (count <= 0) continue // the one-second receive timeout: check isActive again
                    parse(buffer.decodeToString(0, count), from)?.let(onFound)
                }
            }
        }
        return AutoCloseable {
            scope.cancel()
            sockets.forEach { close(it) }
        }
    }

    /** 239.255.255.250 in network byte order, as in_addr holds it. */
    private fun groupAddress(): UInt = GROUP.split('.').map { it.toUInt() }.let { (a, b, c, d) -> a or (b shl 8) or (c shl 16) or (d shl 24) }

    private fun openSocket(port: Int): Int? = memScoped {
        val fd = socket(AF_INET, SOCK_DGRAM, 0)
        if (fd < 0) return null
        val one = alloc<kotlinx.cinterop.IntVar>().apply { value = 1 }
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<kotlinx.cinterop.IntVar>().convert())
        setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, one.ptr, sizeOf<kotlinx.cinterop.IntVar>().convert())
        val timeout = alloc<timeval>().apply {
            tv_sec = 1
            tv_usec = 0
        }
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr, sizeOf<timeval>().convert())
        val address = alloc<sockaddr_in>().apply {
            sin_family = AF_INET.convert()
            sin_port = ((port shr 8) or ((port and 0xFF) shl 8)).convert()
            sin_addr.s_addr = INADDR_ANY
        }
        if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) {
            close(fd)
            return null
        }
        val group = alloc<ip_mreq>().apply {
            imr_multiaddr.s_addr = groupAddress()
            imr_interface.s_addr = INADDR_ANY
        }
        setsockopt(fd, IPPROTO_IP, IP_ADD_MEMBERSHIP, group.ptr, sizeOf<ip_mreq>().convert())
        fd
    }
}
