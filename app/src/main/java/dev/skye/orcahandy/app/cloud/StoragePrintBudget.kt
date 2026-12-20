package dev.skye.orcahandy.app.cloud

// A start from the printer's storage through Bambu Cloud, timed so its answer always comes back within the router's
// 60 s (SignedControlRouter.STORAGE_PRINT_TIMEOUT_MS). Before, the plugin's wait (55 s) came on top
// of the request (up to 15 s), so a printer's late refusal could arrive after the router had given up, and be dropped.
// Top-level, so a plain JVM test can check the arithmetic without loading BambuCloud.

/** A storage print's whole start, the printer's answer included. */
internal const val STORAGE_PRINT_BUDGET_MS = 57_000L

/** How long a storage print waits for the plugin's answer at most (Studio's task creation takes a while). */
internal const val STORAGE_PRINT_WAIT_MS = 55_000L

/** Kept for the printer's own answer after the plugin's (it comes in about a second). */
internal const val PRINT_ANSWER_RESERVE_MS = 3_000L

/** How long a storage print still waits for the plugin's answer, [elapsedMs] into its start: never past the budget. */
internal fun storagePluginWaitMs(elapsedMs: Long): Long =
    (STORAGE_PRINT_BUDGET_MS - PRINT_ANSWER_RESERVE_MS - elapsedMs).coerceIn(0L, STORAGE_PRINT_WAIT_MS)
