package dev.skye.orcahandy.core.stats

// The weekly summary's dates, with java.time from the app (shared core, 12 Dec: the summary text is shared).

/** The week before the one holding [now]: last Monday 00:00 to this Monday 00:00, in [zone]. */
fun previousWeek(now: java.time.ZonedDateTime): Pair<Long, Long> {
    val thisMonday = now.toLocalDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        .atStartOfDay(now.zone)
    return thisMonday.minusWeeks(1).toInstant().toEpochMilli() to thisMonday.toInstant().toEpochMilli()
}

/** "2026-W50": the ISO week holding [date], to remember which weeks had their summary. */
fun weekKey(date: java.time.LocalDate): String =
    "%d-W%02d".format(date.get(java.time.temporal.IsoFields.WEEK_BASED_YEAR), date.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR))
