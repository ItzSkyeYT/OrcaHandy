package dev.skye.orcahandy.core.lan

/** One filament a plate uses, as the slicer wrote it in `Metadata/slice_info.config`. */
data class PlateFilament(
    /** The project's filament number, from 1 (the spool mapping's index is this minus 1). */
    val id: Int,
    /** "PLA", "PETG-CF". */
    val type: String,
    /** RRGGBBAA, upper case, as the AMS reports colours. */
    val color: String?,
    /** Bambu's filament id, "GFA00"; null when not written. */
    val filamentId: String?,
    val usedGrams: Double?,
)

/** One plate of a sliced 3MF. */
data class PlateDetails(
    /** From 1. */
    val index: Int,
    val name: String?,
    val predictionSeconds: Long?,
    val weightGrams: Double?,
    val filaments: List<PlateFilament>,
    /** The plate's picture inside the 3MF ("Metadata/plate_1.png"), for SUB_FILE. */
    val thumbnailPath: String,
)
