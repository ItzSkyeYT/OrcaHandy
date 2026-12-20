package dev.skye.orcahandy.app.ui

import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import dev.skye.orcahandy.core.stats.SpoolBrands
import dev.skye.orcahandy.core.stats.SpoolLedger
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.stats.SpoolList

/**
 * "Your spools" (#12): every spool OrcaHandy has seen in an AMS, where it is, and what's left on
 * it by OrcaHandy's own estimate; the ones taken out on the shelf; used-up ones for a month. Adding spools by
 * hand, NFC tags and label scans come next. The bottom bar's Spools tab, without a back arrow there.
 */
@Composable
fun SpoolsPage(rows: List<SpoolList.Row>, printerName: (String) -> String, onBack: (() -> Unit)?, nowMs: Long = System.currentTimeMillis()) {
    val store = (LocalContext.current.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.spools
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SpoolList.Row?>(null) }
    if (adding) {
        AddSpoolSheet(
            rows,
            onDismiss = { adding = false },
            // A sticker this phone knows: that spool opens, rather than a second copy of it.
            onKnown = { row -> adding = false; editing = row },
        ) { added, net, grams, sticker, spoolId -> store.addByHand(added, net, grams, sticker, spoolId); adding = false }
    }
    editing?.let { row ->
        SpoolAmountDialog(
            row,
            // A loaded spool without a Bambu tag may be one already on the shelf (added by hand).
            shelfMatches = if (row.loaded && !row.tagged) rows.filter { it.byHand && it.place == SpoolList.Place.SHELF && it.type.equals(row.type, ignoreCase = true) } else emptyList(),
            onMerge = { shelf -> store.merge(shelf.key, row.key); editing = null },
            onDismiss = { editing = null },
            onSet = { grams -> store.setGramsLeft(row.key, grams); editing = null },
            onWritten = { sticker -> store.setSticker(row.key, sticker) },
            onForget = { store.forget(row.key); editing = null },
        )
    }
    val side = rememberWindowShape().hasTwoColumns
    SettingsPage(
        title = "Your spools", onBack = onBack,
        actions = { if (side) Button(onClick = { adding = true }, modifier = Modifier.padding(end = 16.dp)) { Text("Add a spool") } },
    ) {
        if (!side) item(key = "add") {
            Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Add a spool")
            }
        }
        if (rows.isEmpty()) {
            item(key = "empty") {
                Text(
                    "No spools yet. AMS spools show up here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        SpoolList.Place.entries.forEach { place ->
            val shown = rows.filter { it.place == place }
            if (shown.isEmpty()) return@forEach
            item(key = "header-$place") {
                SettingsHeader(
                    when (place) {
                        SpoolList.Place.LOADED -> "In your printers (${shown.size})"
                        SpoolList.Place.SHELF -> "On the shelf (${shown.size})"
                        SpoolList.Place.USED_UP -> "Used up (${shown.size})"
                    },
                )
            }
            item(key = "group-$place") {
                SettingsGroup {
                    shown.forEachIndexed { index, row ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 72.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        SpoolListRow(row, printerName, nowMs, onOpen = { editing = row })
                    }
                }
            }
        }
        if (rows.any { it.place == SpoolList.Place.USED_UP }) {
            item(key = "used-up-note") {
                Text(
                    "Used-up spools stay a month.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SpoolListRow(row: SpoolList.Row, printerName: (String) -> String, nowMs: Long, onOpen: () -> Unit) {
    val where = row.printerId?.let { id ->
        val place = listOfNotNull(row.slot, printerName(id)).joinToString(" on ")
        if (row.loaded) place else "Last in $place" + (row.seenAtMs?.let { " · ${ago(nowMs - it)}" } ?: "")
    } ?: if (row.byHand) listOfNotNull(row.brand?.takeIf { !row.name.contains(it, ignoreCase = true) }, "added by hand").joinToString(" · ") else "In a printer now"
    // Both figures when they part: the count from the prints, and the AMS's own, coarser one.
    val amsSays = row.amsPercent?.takeIf { ams -> row.percent?.let { kotlin.math.abs(it - ams) >= 2 } == true }?.let { " · AMS says $it %" }.orEmpty()
    val amount = row.grams?.let { grams -> "$grams g" + (row.percent?.let { " · $it %" } ?: "") + amsSays } ?: "Amount unknown"
    Row(
        Modifier
            .popsFrom(20f)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(if (row.place == SpoolList.Place.USED_UP) 0.6f else 1f)
            .semantics(mergeDescendants = true) { contentDescription = "${row.name}, $amount, $where" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = spoolColor(row.color) ?: MaterialTheme.colorScheme.surfaceContainerHighest
        androidx.compose.foundation.layout.Box(
            Modifier.size(40.dp).clip(CircleShape).background(color)
                .border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                listOfNotNull(row.type?.takeIf { !row.name.contains(it, ignoreCase = true) }, where, if (row.tagged) "Bambu tag" else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.grams?.let { "$it g" } ?: "?", style = MaterialTheme.typography.titleMedium)
            RemainBar(row.percent, spoolColor(row.color))
        }
    }
}

private fun ago(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 60 -> "just now"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        minutes < 2 * 24 * 60 -> "yesterday"
        else -> "${minutes / (24 * 60)} days ago"
    }
}

private val MATERIALS = listOf("PLA", "PETG", "ABS", "ASA", "TPU", "PLA-CF", "PETG-CF", "PA", "PC", "PVA")
private val POPULAR_BRANDS = listOf("Bambu Lab", "Polymaker", "eSun", "Sunlu", "Prusament", "ELEGOO", "Overture", "Creality")
private val SPOOL_SIZES = listOf(250, 500, 750, 1000, 2000)

/** The pill after the sizes: any other total, typed (for rolls over 2 kg). */
private const val OTHER_SIZE = -1

/** How the owner says what's left: full, weighed on a kitchen scale, or typed. */
private enum class LeftBy(val label: String) { FULL("Full"), WEIGH("Weigh it"), TYPE("Type it") }

/** Grams of filament left, from the way chosen; null while what was typed isn't a number yet. */
private fun gramsLeft(by: LeftBy, net: Int, scale: String, empty: String, typed: String): Int? = when (by) {
    LeftBy.FULL -> net
    LeftBy.WEIGH -> scale.toIntOrNull()?.let { s -> empty.toIntOrNull()?.let { e -> SpoolBrands.gramsLeft(s, e).coerceAtMost(net) } }
    LeftBy.TYPE -> typed.toIntOrNull()?.coerceIn(0, net)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AddSpoolSheet(
    rows: List<SpoolList.Row>,
    onDismiss: () -> Unit,
    onKnown: (SpoolList.Row) -> Unit,
    onAdd: (added: SpoolLedger.Added, netGrams: Int, grams: Int, stickerId: String?, spoolId: String?) -> Unit,
) {
    var sticker by remember { mutableStateOf<String?>(null) }
    var spoolId by remember { mutableStateOf<String?>(null) }
    var brand by remember { mutableStateOf("") }
    var material by remember { mutableStateOf<String?>("PLA") }
    var otherMaterial by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var color by remember { mutableStateOf(BAMBU_PALETTE.first()) }
    var custom by remember { mutableStateOf(false) }
    var net by remember { mutableStateOf(1000) }
    // Any total the pills don't have (a 3 kg or 5 kg roll): typed, 50 g to 10 kg as the ledger keeps them.
    var otherNet by remember { mutableStateOf<String?>(null) }
    val netNow: Int? = otherNet.let { typedNet -> if (typedNet == null) net else typedNet.toIntOrNull()?.takeIf { it in 50..10_000 } }
    // A size read from a tag or a label: its pill, else typed exactly (before, a 3 kg roll became the 2 kg pill).
    val pickNet: (Int) -> Unit = { n -> if (n in SPOOL_SIZES) { net = n; otherNet = null } else otherNet = n.toString() }
    var leftBy by remember { mutableStateOf(LeftBy.FULL) }
    var scale by remember { mutableStateOf("") }
    var empty by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    // The empty spool's weight follows the brand (SpoolmanDB's 1 kg spools) until the owner types their own.
    var emptyTyped by remember { mutableStateOf(false) }
    val known = SpoolBrands.emptySpoolGrams(brand)?.takeIf { netNow == 1000 }
    if (!emptyTyped) empty = known?.toString().orEmpty()
    val type = (material ?: otherMaterial.trim()).takeIf { it.isNotEmpty() && (material != null || otherMaterial.isNotBlank()) }
    val left = gramsLeft(leftBy, netNow ?: net, scale, empty, typed)
    // Its own NFC tag fills everything in (Bambu's rolls, OpenPrintTag on Prusament spools, OpenSpool stickers).
    var scanning by remember { mutableStateOf(false) }
    var tagNote by remember { mutableStateOf<String?>(null) }
    var readingLabel by remember { mutableStateOf(false) }
    if (readingLabel) {
        LabelScanner(
            onUse = { guess ->
                readingLabel = false
                guess.brand?.let { brand = it }
                guess.material?.let { m -> if (m in MATERIALS) material = m else { material = null; otherMaterial = m } }
                guess.netGrams?.let(pickNet)
                tagNote = "Read from its label. Check it, then set what's left."
            },
            onDismiss = { readingLabel = false },
        )
    }
    SpoolTagReader(scanning) { spool, id, problem ->
        val known = id?.let { rows.firstOrNull { row -> row.stickerId.equals(it, ignoreCase = true) } }
            ?: spool?.spoolId?.let { own -> rows.firstOrNull { it.key == SpoolLedger.keyOfTag(own) } }
        if (known != null) {
            scanning = false
            onKnown(known)
            return@SpoolTagReader
        }
        if (spool == null) {
            // Still listening: the next try needs no tap.
            tagNote = problem
            return@SpoolTagReader
        }
        scanning = false
        spool.brand?.let { brand = it }
        spool.type?.let { t -> if (t.uppercase() in MATERIALS) material = t.uppercase() else { material = null; otherMaterial = t } }
        name = spool.name.orEmpty()
        spool.color?.let { color = it }
        spool.netGrams?.let(pickNet)
        spool.emptySpoolGrams?.let { empty = it.toString(); emptyTyped = true }
        if (spool.gramsLeft != null) {
            leftBy = LeftBy.TYPE
            typed = spool.gramsLeft.toString()
        }
        sticker = id
        spoolId = spool.spoolId
        tagNote = "Read from its ${spool.format} tag" + listOfNotNull(spool.minNozzle, spool.maxNozzle).takeIf { it.size == 2 }?.let { " · nozzle ${it[0]}–${it[1]} °C" }.orEmpty() + "." +
            if (spool.gramsLeft == null) " Set what's left below." else ""
    }
    // Half of a phone on its side is two lines: whole at once there.
    AppSheet(onDismiss, whole = rememberWindowShape().isShort) {
        Column(
            Modifier.notesTaps().fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Add a spool", style = MaterialTheme.typography.titleLarge)
            if (nfcReady()) {
                androidx.compose.material3.OutlinedButton(onClick = { scanning = !scanning; tagNote = null }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (scanning) "Hold the phone to the tag… (tap to stop)" else "Scan its NFC tag")
                }
            }
            if (scanning) {
                Text(
                    "On Bambu rolls it's on the side, halfway between hole and rim. Nothing? Turn the roll a little.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.material3.OutlinedButton(onClick = { readingLabel = true; tagNote = null }, modifier = Modifier.fillMaxWidth()) {
                Text("Read its label with the camera")
            }
            tagNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedTextField(brand, { brand = it }, label = { Text("Brand") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val suggestions = if (brand.isBlank()) POPULAR_BRANDS
            else SpoolBrands.names.filter { it.contains(brand.trim(), ignoreCase = true) && !it.equals(brand.trim(), ignoreCase = true) }.take(6)
            if (suggestions.isNotEmpty()) {
                ChoicePills(suggestions, -1, { brand = suggestions[it] })
            }
            Text("Material", style = MaterialTheme.typography.titleSmall)
            ChoicePills(
                MATERIALS + "Other", if (material != null) MATERIALS.indexOf(material) else if (otherMaterial.isNotBlank()) MATERIALS.size else -1,
                { material = MATERIALS.getOrNull(it) },
            )
            if (material == null) {
                OutlinedTextField(otherMaterial, { otherMaterial = it }, label = { Text("Material") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name (optional), like PolyTerra PLA") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Colour", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(BAMBU_PALETTE) { rgba -> Swatch(spoolColor(rgba)!!, selected = rgba == color, label = "#" + rgba.take(6)) { color = rgba } }
                item {
                    ChoicePills(listOf("Other"), if (color !in BAMBU_PALETTE) 0 else -1, { custom = true })
                }
            }
            Text("Spool size", style = MaterialTheme.typography.titleSmall)
            ChoicePills(
                SPOOL_SIZES + OTHER_SIZE,
                if (otherNet != null) OTHER_SIZE else net,
                { size -> when { size == OTHER_SIZE -> "Other"; size >= 1000 -> "${size / 1000} kg"; else -> "$size g" } },
                scrolls = true,
            ) { picked -> if (picked == OTHER_SIZE) { if (otherNet == null) otherNet = "" } else { net = picked; otherNet = null } }
            otherNet?.let { typedNet ->
                OutlinedTextField(
                    value = typedNet,
                    onValueChange = { otherNet = it.filter(Char::isDigit).take(5) },
                    label = { Text("Filament on a full roll") },
                    suffix = { Text("g") },
                    supportingText = { Text("Without the spool itself: 3000 for a 3 kg roll") },
                    isError = typedNet.isNotEmpty() && netNow == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text("What's left", style = MaterialTheme.typography.titleSmall)
            LeftByFields(leftBy, { leftBy = it }, scale, { scale = it }, empty, { empty = it; emptyTyped = true }, typed, { typed = it }, known, brand)
            Button(
                onClick = {
                    val t = type ?: return@Button
                    onAdd(
                        SpoolLedger.Added(brand.trim().ifEmpty { null }, t, name.trim().ifEmpty { null }, color, System.currentTimeMillis()),
                        netNow ?: return@Button,
                        left ?: return@Button,
                        sticker,
                        spoolId,
                    )
                },
                enabled = type != null && left != null,
                modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
            ) { Text(left?.let { "Add, $it g left" } ?: "Add") }
        }
    }
    if (custom) CustomColorDialog(color, onPick = { color = it; custom = false }, onDismiss = { custom = false })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeftByFields(
    leftBy: LeftBy,
    onLeftBy: (LeftBy) -> Unit,
    scale: String,
    onScale: (String) -> Unit,
    empty: String,
    onEmpty: (String) -> Unit,
    typed: String,
    onTyped: (String) -> Unit,
    known: Int?,
    brand: String,
) {
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
    ChoicePills(LeftBy.entries, leftBy, { it.label }, onSelect = onLeftBy)
    when (leftBy) {
        LeftBy.FULL -> Unit
        LeftBy.WEIGH -> {
            OutlinedTextField(scale, { onScale(it.filter(Char::isDigit).take(5)) }, label = { Text("On the scale (g), spool and all") }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(empty, { onEmpty(it.filter(Char::isDigit).take(4)) }, label = { Text("The empty spool (g)") }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.fillMaxWidth())
            Text(
                if (known != null && empty == known.toString()) "$brand's empty 1 kg spools: about $known g (SpoolmanDB)."
                else "Weigh an empty one, or check the maker's site.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LeftBy.TYPE -> OutlinedTextField(typed, { onTyped(it.filter(Char::isDigit).take(5)) }, label = { Text("Filament left (g)") }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.fillMaxWidth())
    }
}

/** A spool's own menu (#12): weigh it or say what's left, or take it off the list. */
@Composable
private fun SpoolAmountDialog(
    row: SpoolList.Row,
    shelfMatches: List<SpoolList.Row>,
    onMerge: (SpoolList.Row) -> Unit,
    onDismiss: () -> Unit,
    onSet: (Int) -> Unit,
    onWritten: (String) -> Unit,
    onForget: () -> Unit,
) {
    var leftBy by remember { mutableStateOf(LeftBy.WEIGH) }
    var scale by remember { mutableStateOf("") }
    val known = SpoolBrands.emptySpoolGrams(row.brand ?: if (row.tagged) "Bambu Lab" else null)?.takeIf { row.netGrams == 1000 }
    var empty by remember { mutableStateOf(known?.toString().orEmpty()) }
    var typed by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf(false) }
    val left = gramsLeft(leftBy, row.netGrams, scale, empty, typed)
    // A sticker for a spool without a tag (the format is the user's pick, OpenPrintTag recommended).
    var writingFormat by remember { mutableStateOf<String?>(null) }
    var writeNote by remember { mutableStateOf<String?>(null) }
    // Built once per write (a fresh instance id each time, as the spec asks), not on every redraw.
    val message = remember(writingFormat) { writingFormat?.let { format ->
        val type = row.type ?: "PLA"
        if (format == "OpenPrintTag") {
            val uuid = java.util.UUID.randomUUID()
            val bytes = java.nio.ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
            android.nfc.NdefMessage(
                android.nfc.NdefRecord.createMime(
                    dev.skye.orcahandy.core.stats.SpoolTags.OPENPRINTTAG_MIME,
                    dev.skye.orcahandy.core.stats.SpoolTags.encodeOpenPrintTag(
                        row.brand, type, row.name.takeIf { it != type }, row.color, row.netGrams,
                        SpoolBrands.emptySpoolGrams(row.brand)?.takeIf { row.netGrams == 1000 }, row.grams ?: row.netGrams, bytes,
                    ),
                ),
            )
        } else {
            android.nfc.NdefMessage(
                android.nfc.NdefRecord.createMime(
                    "application/json",
                    dev.skye.orcahandy.core.stats.SpoolTags.encodeOpenSpool(row.brand, type, row.color, null, null).toByteArray(),
                ),
            )
        }
    } }
    SpoolTagWriter(message) { result, written ->
        writingFormat = null
        writeNote = result
        written?.let(onWritten)
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(row.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    row.grams?.let { "About $it g left." } ?: "Amount unknown.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (row.loaded && row.tagged) {
                    Text(
                        "The AMS's reading still adjusts it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (shelfMatches.isNotEmpty()) {
                    Text("Is it one from your shelf?", style = MaterialTheme.typography.titleSmall)
                    shelfMatches.forEach { shelf ->
                        TextButton(onClick = { onMerge(shelf) }) {
                            Text("Yes: ${shelf.name}" + (shelf.grams?.let { ", $it g" } ?: ""))
                        }
                    }
                    HorizontalDivider()
                }
                LeftByFields(leftBy, { leftBy = it }, scale, { scale = it }, empty, { empty = it }, typed, { typed = it }, known, row.brand ?: "Bambu Lab")
                // A Bambu spool has its own RFID: a sticker only for the others.
                if (!row.tagged && row.type != null && nfcReady()) {
                    HorizontalDivider()
                    Text("NFC tag", style = MaterialTheme.typography.titleSmall)
                    if (writingFormat != null) {
                        Text("Hold a blank NFC sticker (NTAG215 or larger) to the phone…", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { writingFormat = null }) { Text("Stop") }
                    } else {
                        Text(
                            "Scanning the sticker later finds this spool.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ChoicePills(listOf("OpenPrintTag (recommended)", "OpenSpool"), -1, { i ->
                            writeNote = null
                            writingFormat = if (i == 0) "OpenPrintTag" else "OpenSpool"
                        })
                    }
                    writeNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                if (removing) {
                    Text("Remove ${row.name}? If it's in an AMS, it comes back.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            if (removing) TextButton(onClick = onForget) { Text("Remove") }
            else TextButton(onClick = { left?.let(onSet) }, enabled = left != null) { Text(left?.let { "Set $it g" } ?: "Set") }
        },
        dismissButton = {
            if (removing) TextButton(onClick = { removing = false }) { Text("Keep it") }
            else TextButton(onClick = { removing = true }) { Text("Remove") }
        },
    )
}

