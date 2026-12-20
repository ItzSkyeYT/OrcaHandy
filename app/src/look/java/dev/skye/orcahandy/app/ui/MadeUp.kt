package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.app.filament.SpoolAmounts
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsUnit
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.FanStatus
import dev.skye.orcahandy.core.FilamentSlot
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.PrinterSummary
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.stats.FilamentUse
import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintResult
import dev.skye.orcahandy.core.stats.PrintSource
import dev.skye.orcahandy.core.stats.SpoolList
import java.lang.reflect.Proxy

/** A made-up printer, its spools and its history. */
object MadeUp {
    private const val HOUR = 3_600_000L

    val filament = FilamentStatus(
        units = listOf(
            AmsUnit(
                0, AmsKind.AMS_2_PRO, humidityPercent = 43, temperatureCelsius = 21.0,
                slots = listOf(
                    slot(0, "PLA", "PLA Basic", "161616FF", 86), slot(1, "PLA", "PLA Basic", "0A2989FF", 25),
                    slot(2, "PLA", "PLA Basic", "C12E1FFF", 85), slot(3, "PETG", "PETG Basic", "161616FF", 71),
                ),
            ),
        ),
        external = listOf(FilamentSlot(SlotRef(255, 0), present = true)),
        loaded = SlotRef(0, 2),
    )

    private fun slot(n: Int, type: String, name: String, colour: String, percent: Int) =
        FilamentSlot(SlotRef(0, n), present = true, type = type, name = name, color = colour, remainPercent = percent, rfid = true, spoolId = "S$n", weightGrams = 1000, filamentId = "GFA00")

    fun printer(state: PrinterState, id: String = "p2s", name: String = "Workshop P2S"): PrinterUi = presentPrinter(
        PrinterSummary(PrinterId(id), name, "Bambu Lab P2S", ConnectionState.CONNECTED, state, "01.03.00.00"),
        PrinterStatus(
            PrinterId(id), ConnectionState.CONNECTED, state,
            jobName = if (state == PrinterState.IDLE) null else "Maze_Puzzle_Box_-_Honeycomb_design", progressPercent = if (state == PrinterState.PRINTING) 42 else null,
            layer = 164, totalLayers = 392, remainingSeconds = 7_440, nozzleCelsius = 219.6, nozzleTargetCelsius = 220, bedCelsius = 65.0, bedTargetCelsius = 65,
            lightOn = true, fans = listOf(FanStatus(1, 70), FanStatus(3, 30)), airductMode = 0, airduct = true, speedLevel = 2, filament = filament, observedAtEpochMs = Look.NOW - 2_000,
        ),
        Look.NOW,
    ).copy(source = PrinterSource.LOCAL)

    val printing = printer(PrinterState.PRINTING)
    val idle = printer(PrinterState.IDLE, "garage", "Garage P2S")
    val account = BambuCloud.Account(BambuCloud.Phase.SIGNED_IN, nickname = "Robin", printerCount = 1)

    fun filamentUi(likeScreen: Boolean = true) = FilamentUi("p2s", "Workshop P2S", PrinterState.PRINTING, filament, SpoolAmounts(), canControl = true, likeScreen = likeScreen)

    val prints: List<PrintRecord> = listOf("Maze_Puzzle_Box_-_Honeycomb_design", "v2_gingerbread-house_kit", "Laying_Whippet_Statue", "Balisong trainer - High performance", "Carabiner").mapIndexed { i, name ->
        PrintRecord(
            "p$i", PrintSource.THIS_PHONE, "p2s", "Workshop P2S", name, Look.NOW - (i * 20 + 5) * HOUR, Look.NOW - (i * 20 + 2) * HOUR,
            if (i == 3) PrintResult.FAILED else PrintResult.FINISHED, totalLayers = 300, weightGrams = 79.3 - i * 11,
            filaments = listOf(FilamentUse(if (i == 1) "PETG" else "PLA", listOf("#161616FF", "#C12E1FFF", "#0A2989FF")[i % 3], 79.3 - i * 11)),
        )
    }

    val spools: List<SpoolList.Row> = listOf(
        row("a", SpoolList.Place.LOADED, "PLA Basic", "PLA", "161616FF", 860, "A1"), row("b", SpoolList.Place.LOADED, "PLA Basic", "PLA", "0A2989FF", 250, "A2"),
        row("c", SpoolList.Place.LOADED, "PLA Basic", "PLA", "C12E1FFF", 850, "A3"), row("d", SpoolList.Place.LOADED, "PETG Basic", "PETG", "161616FF", 710, "A4"),
        row("e", SpoolList.Place.SHELF, "PLA Matte", "PLA", "F2754EFF", 420, null), row("f", SpoolList.Place.SHELF, "PLA Silk", "PLA", "D4B1DDFF", 130, null),
        row("g", SpoolList.Place.USED_UP, "PLA Basic", "PLA", "FFFFFFFF", 0, null),
    )

    private fun row(key: String, place: SpoolList.Place, name: String, type: String, colour: String, grams: Int, slot: String?): SpoolList.Row =
        make(mapOf("key" to key, "place" to place, "name" to name, "type" to type, "color" to colour, "grams" to grams, "netGrams" to 1000, "printerId" to "p2s", "slot" to slot, "seenAtMs" to Look.NOW - HOUR, "tagged" to true, "loaded" to (slot != null)))

    /** A data class from the values given, with nothing, zero or no for the rest: it needn't follow each new field. */
    private inline fun <reified T : Any> make(values: Map<String, Any?>): T {
        val fields = T::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        val constructor = T::class.java.constructors.first { it.parameterCount == fields.size }
        return constructor.newInstance(*fields.map { f ->
            values.getOrElse(f.name) {
                when (f.type) {
                    Boolean::class.java -> false
                    Int::class.java -> 0
                    Long::class.java -> 0L
                    List::class.java -> emptyList<Any>()
                    else -> null
                }
            }
        }.toTypedArray()) as T
    }

    /** An interface whose every function does nothing. */
    inline fun <reified T : Any> nothing(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        when (method.returnType) {
            Boolean::class.javaPrimitiveType -> true
            Int::class.javaPrimitiveType -> 0
            else -> null
        }
    } as T
}
