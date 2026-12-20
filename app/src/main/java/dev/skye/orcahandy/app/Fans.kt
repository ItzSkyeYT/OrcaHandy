package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.FanIds
import dev.skye.orcahandy.core.FanStatus
import dev.skye.orcahandy.core.PrinterStatus

/*
 * Which fans a printer has, and what to call them, as Bambu Studio does it:
 * printers with an air duct (P2S, H2D, X2D...) list their fans themselves; for
 * the others the part fan is always there and the aux and chamber fans only on
 * the models that have them. Names follow Studio's per-model fan labels
 * (resources/printers/<model>.json), which change with the air-duct mode.
 */

/** The fans to show for [status] on a [model] printer ("Bambu Lab P2S", "P2S"...). */
fun fansFor(model: String?, status: PrinterStatus): List<FanStatus> =
    if (!status.airduct && isA1Family(model)) status.fans.filter { it.id == FanIds.PART } else status.fans

/** A fan's name on [model] in the printer's current air-duct mode, for example "Left aux fan". */
fun fanName(model: String?, status: PrinterStatus?, id: Int): String {
    val mode = status?.airductMode
    val subMode = status?.airductSubMode
    val m = model.orEmpty()
    modelSpecific(m, mode, subMode, id)?.let { return it }
    return when (id) {
        FanIds.HOTEND -> "Hotend fan"
        FanIds.PART -> "Part fan"
        FanIds.AUX -> "Aux fan"
        // Bambu Studio calls fan 3 "Chamber" on the X1 and P1 and "Exhaust" on air-duct printers.
        FanIds.CHAMBER -> if (status?.airduct == true) "Exhaust fan" else "Chamber fan"
        FanIds.HOTEND_2 -> "Second hotend fan"
        FanIds.BOARD -> "Board fan"
        FanIds.INNER_LOOP -> "Heating fan"
        FanIds.AUX_2 -> "Second aux fan"
        else -> "Fan $id"
    }
}

/** The air-duct mode in words ("Cooling"), or null on printers without one. */
fun airductModeName(mode: Int?): String? = when (mode) {
    null -> null
    0 -> "Cooling"
    1 -> "Heating"
    2 -> "Exhaust"
    3 -> "Full cooling"
    else -> null
}

private fun modelSpecific(model: String, mode: Int?, subMode: Int?, id: Int): String? = when {
    // N7: mode 0 {2: Right(Aux), 10: Left(Aux)}, mode 1 {2: Right(Filter), 10: Left(Aux)}.
    hasWord(model, "P2S") -> when (id) {
        FanIds.AUX -> if (mode == 1) "Right filter fan" else "Right aux fan"
        FanIds.AUX_2 -> "Left aux fan"
        else -> null
    }
    // N6: mode 0 {2: Left(Aux), 10: Right(Aux) or Right(Filter) with sub-mode 1}, mode 1 {2: Left(Heating), 10: Right(Filter)}.
    hasWord(model, "X2D") -> when (id) {
        FanIds.AUX -> if (mode == 1) "Left heating fan" else "Left aux fan"
        FanIds.AUX_2 -> if (mode == 1 || subMode == 1) "Right filter fan" else "Right aux fan"
        else -> null
    }
    else -> null
}

/** The A1, A1 mini and A2L have only the part fan (Bambu Studio: no aux, no chamber fan). */
private fun isA1Family(model: String?): Boolean {
    val m = model.orEmpty()
    return hasWord(m, "A1") || hasWord(m, "A2L") || m.contains("A1 mini", ignoreCase = true)
}

private fun hasWord(text: String, word: String): Boolean =
    Regex("(^|[^A-Za-z0-9])${Regex.escape(word)}($|[^A-Za-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(text)
