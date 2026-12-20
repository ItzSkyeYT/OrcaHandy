@file:OptIn(kotlin.time.ExperimentalTime::class)

package dev.skye.orcahandy.core

import kotlin.math.PI
import kotlin.time.Clock
import kotlin.time.TimeSource

// Shared stand-ins for the few JVM calls the core used, so the core can be shared with OrcaHandy on iOS.
// Each gives exactly what the JVM call gave, so Android behaves as before.

/** Wall-clock time in ms since 1970 (System.currentTimeMillis()). */
fun epochMillisNow(): Long = Clock.System.now().toEpochMilliseconds()

private val monotonicOrigin = TimeSource.Monotonic.markNow()

/** A monotonic clock in ns, like System.nanoTime(): only differences between two readings mean anything. */
fun monotonicNanos(): Long = monotonicOrigin.elapsedNow().inWholeNanoseconds

/** Math.toRadians and Math.toDegrees: the same constants, so the same results to the last bit. */
internal fun toRadians(degrees: Double): Double = degrees * DEGREES_TO_RADIANS
internal fun toDegrees(radians: Double): Double = radians * RADIANS_TO_DEGREES

private const val DEGREES_TO_RADIANS = 0.017453292519943295
private const val RADIANS_TO_DEGREES = 57.29577951308232

internal val MATH_PI: Double = PI

/**
 * Cryptographically secure random bytes on every platform, without platform code: Kotlin's Uuid.random() draws from
 * SecureRandom on Android and from the system's generator on iOS. Its 14 bytes that hold no version or variant bits
 * are used (shared core, 12 Dec).
 */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
fun secureRandomBytes(size: Int): ByteArray {
    require(size >= 0)
    val out = ByteArray(size)
    var filled = 0
    while (filled < size) {
        val uuid = kotlin.uuid.Uuid.random().toByteArray()
        for (i in UUID_RANDOM_BYTES) {
            if (filled == size) break
            out[filled++] = uuid[i]
        }
    }
    return out
}

private val UUID_RANDOM_BYTES = intArrayOf(0, 1, 2, 3, 4, 5, 7, 9, 10, 11, 12, 13, 14, 15)

