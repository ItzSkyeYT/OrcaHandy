package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.logFailure
import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.FilamentStatus
import dev.skye.orcahandy.core.sources.makerworld.BambuPrinterCodes
import dev.skye.orcahandy.core.taste.TastePrinter
import dev.skye.orcahandy.core.taste.TasteSettings
import dev.skye.orcahandy.core.taste.TasteThings
import dev.skye.orcahandy.core.taste.ThingSwitch

/**
 * What you have, as For you may use it (§6.6), each part only while its switch is on: your printers by MakerWorld's code,
 * the AMS units and slots your printers report, the filament types in your Spools, this phone by its everyday name, and
 * (only with the Bluetooth switch on and Android's permission) paired devices' names. Cams stay empty: pairing keeps only
 * the name the owner gave the camera, not the phone's model.
 */
fun thingsNow(
    context: Context,
    printerModels: List<String>,
    filament: List<FilamentStatus>,
    spoolTypes: Set<String>,
    s: TasteSettings,
): TasteThings = TasteThings(
    printers = if (!s.uses(ThingSwitch.PRINTERS)) emptyList() else printerModels.mapNotNull { BambuPrinterCodes.codeOf(it) }.distinct().map { TastePrinter(it, 0.4) },
    ams = if (s.uses(ThingSwitch.AMS)) filament.flatMap { f -> f.units.mapNotNull { amsName(it.kind) } }.distinct() else emptyList(),
    amsSlots = if (s.uses(ThingSwitch.AMS)) filament.sumOf { f -> f.units.sumOf { it.slots.size } } else 0,
    // Until a printer reports its filament, keep the default (an external spool holder); after that, go by what it reported.
    externalSpool = !s.uses(ThingSwitch.AMS) || filament.isEmpty() || filament.any { it.external.isNotEmpty() },
    spoolTypes = if (s.uses(ThingSwitch.SPOOLS)) spoolTypes else emptySet(),
    phone = if (s.uses(ThingSwitch.PHONE)) phoneName() else null,
    bluetooth = if (s.uses(ThingSwitch.BLUETOOTH)) pairedNames(context) else emptyList(),
)

/** The product name Taste matches ("AMS 2 Pro", "AMS lite"), or null when the printer didn't say which kind it is. */
private fun amsName(kind: AmsKind): String? = when (kind) {
    AmsKind.AMS -> "AMS"
    AmsKind.AMS_LITE -> "AMS lite"
    AmsKind.AMS_2_PRO -> "AMS 2 Pro"
    AmsKind.AMS_HT -> "AMS HT"
    AmsKind.UNKNOWN -> null
}

/** "Galaxy S24 Ultra" rather than "SM-S928B"; Pixels already say "Pixel 9". */
fun phoneName(): String {
    val model = Build.MODEL ?: return ""
    val samsung = Regex("SM-S9(\\d)(\\d)").find(model)?.let { m ->
        val gen = when (m.groupValues[1]) { "0" -> "S22"; "1" -> "S23"; "2" -> "S24"; "3" -> "S25"; "4" -> "S26"; else -> null }
        val kind = when (m.groupValues[2]) { "1" -> ""; "6" -> "+"; "7" -> " Edge"; "8" -> " Ultra"; else -> null }
        if (gen != null && kind != null) "Galaxy $gen$kind" else null
    }
    return samsung ?: if (model.startsWith("Pixel")) model else "${Build.MANUFACTURER ?: ""} $model".trim()
}

@SuppressLint("MissingPermission")
private fun pairedNames(context: Context): List<String> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
    ) return emptyList()
    return runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().mapNotNull { it.name?.takeIf { n -> n.isNotBlank() } }
    }.logFailure("OrcaMakerWorld", "listing the paired Bluetooth devices").getOrDefault(emptyList())
}
