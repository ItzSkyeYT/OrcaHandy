package dev.skye.orcahandy.core

/**
 * Moves v1 envelope bytes between [BridgePrinterGateway] and an adapter.
 *
 * Implementations are dumb pipes: the future JNI wrapper around
 * native/include/orca_mobile_gateway.h, or a temporary companion-bridge
 * socket. They never parse, log, or rewrite message contents; validation is
 * the gateway's job.
 */
interface BridgeTransport {
    /**
     * Starts delivering inbound messages to [listener]. Callbacks may arrive on
     * any thread and must not be invoked after [stop] returns.
     */
    fun start(listener: Listener)

    /** Queues one UTF-8 request envelope. Must not block on the network. */
    fun send(messageUtf8: ByteArray): BridgeSendResult

    fun stop()

    interface Listener {
        /** One complete UTF-8 envelope. The bytes are owned by the receiver. */
        fun onMessage(messageUtf8: ByteArray)

        /** The adapter went away unexpectedly. [reason] is adapter-written and secret-free. */
        fun onClosed(reason: String)
    }
}

/** Outcome of [BridgeTransport.send], mirroring the C ABI's return codes. */
enum class BridgeSendResult {
    QUEUED,
    NOT_STARTED,
    NOT_IMPLEMENTED,
    FAILED,
    ;

    companion object {
        /** Maps `orca_mobile_gateway_send()` return codes: 0, -1, -2, anything else. */
        fun fromNativeCode(code: Int): BridgeSendResult = when (code) {
            0 -> QUEUED
            -1 -> NOT_STARTED
            -2 -> NOT_IMPLEMENTED
            else -> FAILED
        }
    }
}
