package dev.skye.orcahandy.core

enum class StatusFreshness {
    UNKNOWN,
    FRESH,
    STALE,
}

fun PrinterStatus.freshnessAt(nowEpochMs: Long, maxAgeMs: Long): StatusFreshness {
    require(maxAgeMs >= 0) { "maxAgeMs must not be negative" }
    if (nowEpochMs < observedAtEpochMs) return StatusFreshness.FRESH
    return if (nowEpochMs - observedAtEpochMs <= maxAgeMs) {
        StatusFreshness.FRESH
    } else {
        StatusFreshness.STALE
    }
}
