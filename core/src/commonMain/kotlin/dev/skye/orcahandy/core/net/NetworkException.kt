package dev.skye.orcahandy.core.net

import dev.skye.orcahandy.core.lan.PrinterIdentity
import kotlinx.io.EOFException
import kotlinx.io.IOException

/** A connection failure from shared-code networking (iOS's AppleNetwork), with what kind it was. */
class NetworkException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind { TIMEOUT, REFUSED, UNREACHABLE, UNKNOWN_HOST, TLS, CLOSED, OTHER }
}

/**
 * User-facing text for a failed connection, in the words MqttConnection.describeIoFailure uses on Android for
 * Java's exceptions. Never includes credentials.
 */
fun describeConnectionFailure(error: Throwable): String {
    val chain = generateSequence(error) { it.cause }.toList()
    val messages = chain.mapNotNull { it.message }
    if (messages.any { it.contains(PrinterIdentity.IDENTITY_CHANGED) }) {
        return "${PrinterIdentity.IDENTITY_CHANGED}. Its certificate is new."
    }
    if (messages.any { it.contains(PrinterIdentity.SERIAL_MISMATCH) }) {
        return "Certificate is for another serial. Check the serial number."
    }
    return when (chain.filterIsInstance<NetworkException>().firstOrNull()?.kind) {
        NetworkException.Kind.TIMEOUT -> "The printer didn't answer. Is it switched on?"
        NetworkException.Kind.REFUSED -> "Could not reach the printer. Check its IP address."
        NetworkException.Kind.UNKNOWN_HOST -> "That address could not be found."
        // The usual reason at home is a printer that is switched off, not a phone on another network.
        NetworkException.Kind.UNREACHABLE -> "The printer isn't answering. Switched off?"
        NetworkException.Kind.TLS -> "The secure connection to the printer failed."
        NetworkException.Kind.CLOSED -> "The printer closed the connection."
        else -> if (chain.any { it is EOFException }) "The printer closed the connection." else "Could not connect to the printer."
    }
}
