@file:OptIn(ExperimentalForeignApi::class)

package dev.skye.orcahandy.core.net

import dev.skye.orcahandy.core.lan.PrinterIdentity
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFStringRefVar
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_content_context_get_is_final
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_error_domain_dns
import platform.Network.nw_error_domain_posix
import platform.Network.nw_error_domain_tls
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_error_t
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_protocol_stack_prepend_application_protocol
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_tcp_options_set_connection_timeout
import platform.Network.nw_tcp_options_set_no_delay
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Network.nw_tls_create_options
import platform.Security.SecCertificateCopyCommonName
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateCopySubjectSummary
import platform.Security.SecCertificateRef
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.errSecSuccess
import platform.Security.sec_protocol_options_set_max_tls_protocol_version
import platform.Security.sec_protocol_options_set_min_tls_protocol_version
import platform.Security.sec_protocol_options_set_verify_block
import platform.Security.sec_trust_copy_ref
import platform.Security.sec_trust_t
import platform.Security.tls_protocol_version_TLSv12
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_data_get_size
import platform.darwin.dispatch_data_t
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.ECANCELED
import platform.posix.ECONNREFUSED
import platform.posix.ECONNRESET
import platform.posix.EHOSTDOWN
import platform.posix.EHOSTUNREACH
import platform.posix.ENETDOWN
import platform.posix.ENETUNREACH
import platform.posix.ENOTCONN
import platform.posix.EPIPE
import platform.posix.ETIMEDOUT
import platform.posix.memcpy

/** What a TLS connection to a printer checks: PrinterTls's pin and serial, decided by [PrinterIdentity]. */
class PrinterTlsCheck(
    /** The fingerprint to require (hex SHA-256), or null on first use. */
    val pinnedSha256: String?,
    /** The serial the certificate must name, or null. */
    val expectedSerial: String?,
    /** Receives the fingerprint presented, to store on first use. */
    val seen: (String) -> Unit = {},
)

/**
 * A [ByteConnection] on Apple's Network framework, for iOS: TCP, or TLS 1.2 over it with the printer's certificate checked as PrinterTls checks it on Android.
 * Network framework answers on a dispatch queue; this turns that into ByteConnection's blocking calls. One receive
 * is outstanding at a time and what it brings is kept, so a read that times out loses nothing.
 */
class AppleNetworkConnection private constructor(
    private val connection: nw_connection_t,
    private val queue: dispatch_queue_t,
    private val shared: Shared,
) : ByteConnection {
    /** What the queue's callbacks and the blocking callers share, guarded by [lock]. */
    private class Shared {
        val lock = NSCondition()
        var ready = false
        var failure: NetworkException? = null
        var refusal: String? = null
        val chunks = ArrayDeque<ByteArray>()
        var chunkOffset = 0
        var receiving = false
        var ended = false
        var closed = false
    }

    private class SendResult {
        var failure: NetworkException? = null
    }

    override var readTimeoutMs: Int = 0

    private var output = ByteArray(OUTPUT_START)
    private var outputSize = 0

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset + length <= buffer.size) { "Bad range." }
        if (length == 0) return 0
        val s = shared
        s.lock.lock()
        try {
            val timeout = readTimeoutMs
            val deadline = if (timeout > 0) NSDate.dateWithTimeIntervalSinceNow(timeout / 1000.0) else null
            while (s.chunks.isEmpty()) {
                if (s.closed) throw NetworkException(NetworkException.Kind.CLOSED, "The connection was closed.")
                s.failure?.let { throw it }
                if (s.ended) return -1
                if (!s.receiving) receiveLocked()
                if (deadline == null) {
                    s.lock.wait()
                } else if (!s.lock.waitUntilDate(deadline) && s.chunks.isEmpty() && !s.ended && s.failure == null && !s.closed) {
                    throw NetworkException(NetworkException.Kind.TIMEOUT, "Read timed out after $timeout ms.")
                }
            }
            val chunk = s.chunks.first()
            val n = minOf(length, chunk.size - s.chunkOffset)
            chunk.copyInto(buffer, offset, s.chunkOffset, s.chunkOffset + n)
            s.chunkOffset += n
            if (s.chunkOffset == chunk.size) {
                s.chunks.removeFirst()
                s.chunkOffset = 0
            }
            return n
        } finally {
            s.lock.unlock()
        }
    }

    /** Asks Network framework for the next bytes; call with the lock held. */
    private fun receiveLocked() {
        val s = shared
        s.receiving = true
        nw_connection_receive(connection, 1u, MAX_RECEIVE.convert()) { content, context, isComplete, error ->
            val bytes = content?.let { bytesOf(it) }
            s.lock.lock()
            try {
                s.receiving = false
                if (bytes != null && bytes.isNotEmpty()) s.chunks.addLast(bytes)
                if (error != null) {
                    if (s.failure == null) s.failure = failureOf(error, null, "Receiving")
                } else if (isComplete && (context == null || nw_content_context_get_is_final(context))) {
                    s.ended = true
                }
                s.lock.broadcast()
            } finally {
                s.lock.unlock()
            }
        }
    }

    override fun write(bytes: ByteArray) {
        if (output.size - outputSize < bytes.size) output = output.copyOf(maxOf(output.size * 2, outputSize + bytes.size))
        bytes.copyInto(output, outputSize)
        outputSize += bytes.size
        if (outputSize >= FLUSH_AT) flush()
    }

    override fun flush() {
        if (outputSize == 0) return
        val bytes = output.copyOf(outputSize)
        outputSize = 0
        shared.lock.lock()
        val closed = shared.closed
        shared.lock.unlock()
        if (closed) throw NetworkException(NetworkException.Kind.CLOSED, "The connection was closed.")
        // With the default destructor, dispatch copies the bytes before it returns.
        val data = bytes.usePinned { dispatch_data_create(it.addressOf(0), bytes.size.convert(), queue, null) }
        val done = dispatch_semaphore_create(0)
        val result = SendResult()
        // Each send is its own complete message, as with NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT; that constant can't
        // be used from Kotlin (reading it crashed with "Converting Obj-C blocks … is not supported").
        nw_connection_send(connection, data, nw_content_context_create("orcahandy"), true) { error ->
            if (error != null) result.failure = failureOf(error, null, "Sending")
            dispatch_semaphore_signal(done)
        }
        dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
        result.failure?.let { throw it }
    }

    override fun close() {
        shared.lock.lock()
        val already = shared.closed
        shared.closed = true
        shared.lock.broadcast()
        shared.lock.unlock()
        if (!already) nw_connection_cancel(connection)
    }

    companion object {
        private const val MAX_RECEIVE = 65_536
        private const val FLUSH_AT = 65_536
        private const val OUTPUT_START = 8_192

        /**
         * Connects to [host]:[port] within [connectTimeoutMs]; with [tls], over TLS 1.2 (all printers speak; P2S
         * firmware 01.02 never answers a TLS 1.3 hello) to a certificate that passes [PrinterIdentity].
         *
         * @throws NetworkException when it can't; its kind says why, and a refused certificate carries
         *   PrinterIdentity's words, so [describeConnectionFailure] says what Android says.
         */
        fun open(host: String, port: Int, connectTimeoutMs: Int, tls: PrinterTlsCheck? = null): AppleNetworkConnection {
            val queue = dispatch_queue_create("dev.skye.orcahandy.net", null)
            val shared = Shared()
            val parameters = nw_parameters_create()
            val stack = nw_parameters_copy_default_protocol_stack(parameters)
            val tcp = nw_tcp_create_options()
            nw_tcp_options_set_no_delay(tcp, true)
            nw_tcp_options_set_connection_timeout(tcp, ((connectTimeoutMs + 999) / 1000).coerceAtLeast(1).convert())
            nw_protocol_stack_set_transport_protocol(stack, tcp)
            if (tls != null) {
                val tlsOptions = nw_tls_create_options()
                val security = nw_tls_copy_sec_protocol_options(tlsOptions)
                sec_protocol_options_set_min_tls_protocol_version(security, tls_protocol_version_TLSv12)
                sec_protocol_options_set_max_tls_protocol_version(security, tls_protocol_version_TLSv12)
                sec_protocol_options_set_verify_block(security, { _, trust, complete ->
                    val refusal = refusalOf(trust, tls)
                    if (refusal != null) {
                        shared.lock.lock()
                        shared.refusal = refusal
                        shared.lock.unlock()
                    }
                    complete?.invoke(refusal == null)
                }, queue)
                nw_protocol_stack_prepend_application_protocol(stack, tlsOptions)
            }
            val connection = nw_connection_create(nw_endpoint_create_host(host, port.toString()), parameters)
            nw_connection_set_queue(connection, queue)
            nw_connection_set_state_changed_handler(connection) { state, error ->
                shared.lock.lock()
                try {
                    when (state) {
                        nw_connection_state_ready -> shared.ready = true
                        // Waiting means Network framework would retry later; a client wants the reason now.
                        nw_connection_state_waiting -> if (!shared.ready && shared.failure == null) {
                            shared.failure = failureOf(error, shared.refusal, "Connecting")
                        }
                        nw_connection_state_failed -> if (shared.failure == null) {
                            shared.failure = failureOf(error, shared.refusal, if (shared.ready) "The connection" else "Connecting")
                        }
                        nw_connection_state_cancelled -> shared.closed = true
                        else -> {}
                    }
                    shared.lock.broadcast()
                } finally {
                    shared.lock.unlock()
                }
            }
            nw_connection_start(connection)

            val failure: NetworkException?
            shared.lock.lock()
            try {
                val deadline = NSDate.dateWithTimeIntervalSinceNow(connectTimeoutMs.coerceAtLeast(1) / 1000.0)
                while (!shared.ready && shared.failure == null) {
                    if (!shared.lock.waitUntilDate(deadline) && !shared.ready && shared.failure == null) {
                        shared.failure = NetworkException(NetworkException.Kind.TIMEOUT, "Connecting timed out after $connectTimeoutMs ms.")
                    }
                }
                failure = if (shared.ready) null else shared.failure
            } finally {
                shared.lock.unlock()
            }
            if (failure != null) {
                nw_connection_cancel(connection)
                throw failure
            }
            return AppleNetworkConnection(connection, queue, shared)
        }

        /** Null when the certificate is the printer's (PrinterIdentity's checks), otherwise why not. */
        private fun refusalOf(trust: sec_trust_t?, check: PrinterTlsCheck): String? {
            val noCertificate = "The printer sent no certificate."
            val secTrust = trust?.let { sec_trust_copy_ref(it) } ?: return noCertificate
            try {
                val chain = SecTrustCopyCertificateChain(secTrust) ?: return noCertificate
                try {
                    if (CFArrayGetCount(chain) < 1) return noCertificate
                    val leaf: SecCertificateRef = CFArrayGetValueAtIndex(chain, 0)?.reinterpret() ?: return noCertificate
                    val der = SecCertificateCopyData(leaf) ?: return noCertificate
                    val bytes = try {
                        val length = CFDataGetLength(der).toInt()
                        if (length == 0) ByteArray(0) else CFDataGetBytePtr(der)!!.reinterpret<ByteVar>().readBytes(length)
                    } finally {
                        CFRelease(der)
                    }
                    val commonName = memScoped {
                        val name = alloc<CFStringRefVar>()
                        if (SecCertificateCopyCommonName(leaf, name.ptr) == errSecSuccess) takeString(name.value) else null
                    }
                    val subject = takeString(SecCertificateCopySubjectSummary(leaf))
                    return PrinterIdentity.refusal(bytes, commonName, subject, check.pinnedSha256, check.expectedSerial, check.seen)
                } finally {
                    CFRelease(chain)
                }
            } finally {
                CFRelease(secTrust)
            }
        }

        private fun takeString(value: CFStringRef?): String? = value?.let { CFBridgingRelease(it) as? String }

        private fun bytesOf(data: dispatch_data_t): ByteArray {
            val size = dispatch_data_get_size(data).toInt()
            val bytes = ByteArray(size)
            if (size == 0) return bytes
            bytes.usePinned { pinned ->
                dispatch_data_apply(data) { _, offset, buffer, length ->
                    memcpy(pinned.addressOf(offset.toInt()), buffer, length)
                    true
                }
            }
            return bytes
        }

        /** A NetworkException for a Network framework error; a refused certificate keeps PrinterIdentity's words. */
        private fun failureOf(error: nw_error_t?, refusal: String?, doing: String): NetworkException {
            if (refusal != null) return NetworkException(NetworkException.Kind.TLS, refusal)
            if (error == null) return NetworkException(NetworkException.Kind.OTHER, "$doing failed.")
            val domain = nw_error_get_error_domain(error)
            val code = nw_error_get_error_code(error)
            val (kind, name) = when (domain) {
                nw_error_domain_dns -> NetworkException.Kind.UNKNOWN_HOST to "DNS"
                nw_error_domain_tls -> NetworkException.Kind.TLS to "TLS"
                nw_error_domain_posix -> when (code) {
                    ECONNREFUSED -> NetworkException.Kind.REFUSED
                    ETIMEDOUT -> NetworkException.Kind.TIMEOUT
                    EHOSTUNREACH, ENETUNREACH, ENETDOWN, EHOSTDOWN -> NetworkException.Kind.UNREACHABLE
                    ECONNRESET, EPIPE, ECANCELED, ENOTCONN -> NetworkException.Kind.CLOSED
                    else -> NetworkException.Kind.OTHER
                } to "POSIX"
                else -> NetworkException.Kind.OTHER to "domain $domain"
            }
            return NetworkException(kind, "$doing failed ($name error $code).")
        }
    }
}
