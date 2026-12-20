package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import java.io.Closeable
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bambu printers announce themselves every few seconds with an SSDP NOTIFY (multicast to
 * 239.255.255.250 and broadcast, on UDP 2021 and 1990), the way Bambu Studio and OrcaSlicer find
 * them: `USN` is the serial, `Location` the address, `DevName.bambu.com` its name and
 * `DevModel.bambu.com` its model. Nothing is sent; this only listens.
 */
object BambuDiscovery {
    val PORTS = listOf(2021, 1990)
    private const val GROUP = "239.255.255.250"

    /** The printer [text] announces, or null when it is not a Bambu printer's NOTIFY. */
    fun parse(text: String, from: String? = null): FoundPrinter? = BambuAnnouncements.parse(text, from)

    /**
     * Listens on the announcement ports until [close]; each printer heard is passed to [onFound] (on a
     * listener thread), every time it announces. On Android the caller holds a multicast lock meanwhile.
     */
    fun listen(ports: List<Int> = PORTS, onFound: (FoundPrinter) -> Unit): Closeable {
        val running = AtomicBoolean(true)
        val heard = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val sockets = ports.mapNotNull { port ->
            runCatching {
                MulticastSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1_000
                    bind(InetSocketAddress(port))
                    runCatching { joinGroup(InetAddress.getByName(GROUP)) }.logFailure(LogWords.PRINTER, "discovery: joining the multicast group on port $port")
                }
            }.logFailure(LogWords.PRINTER, "discovery: listening on port $port").getOrNull()
        }
        OrcaLog.i(LogWords.PRINTER, "discovery: listening on ${sockets.size} of ${ports.size} port(s)")
        sockets.forEach { socket ->
            Thread({
                val buffer = ByteArray(2_048)
                while (running.get()) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (timeout: SocketTimeoutException) {
                        continue
                    } catch (closed: Exception) {
                        if (running.get()) OrcaLog.failed(LogWords.PRINTER, "discovery: reading port ${socket.localPort}", closed)
                        break
                    }
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    parse(text, packet.address?.hostAddress)?.let { found ->
                        if (heard.add(found.serial)) {
                            OrcaLog.i(LogWords.PRINTER, "discovery: heard ${found.name ?: "a printer"} ${Redact.serial(found.serial)}, model ${found.model ?: "?"}, at ${found.host}, mode ${found.connect ?: "?"}")
                        }
                        onFound(found)
                    }
                }
            }, "bambu-discovery-${socket.localPort}").apply {
                isDaemon = true
                start()
            }
        }
        return Closeable {
            running.set(false)
            OrcaLog.i(LogWords.PRINTER, "discovery: stopped, ${heard.size} printer(s) heard")
            sockets.forEach { runCatching { it.close() } }
        }
    }
}
