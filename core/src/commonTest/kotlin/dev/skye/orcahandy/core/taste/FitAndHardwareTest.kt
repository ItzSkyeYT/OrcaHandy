package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.taste.TasteFixtures.item
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Fit and hardware. */
class FitAndHardwareTest {
    private fun tokens(s: String) = Products.tokens(s)
    private fun match(p: Product, s: String) = Products.match(p, tokens(s))

    @Test
    fun hardwareWordsSplitWhereAWordMeetsDigits() {
        assertEquals(listOf("galaxy", "watch", "7"), tokens("Galaxy Watch7").toList())
        assertEquals(listOf("s23", "ultra"), tokens("S23Ultra").toList())
        assertEquals(listOf("x1c", "p2s", "a1", "m3"), tokens("X1C / P2S, A1 & M3").toList())
        assertEquals(listOf("buds", "2", "pro"), tokens("Buds2 Pro").toList())
        assertEquals(listOf("wh", "1000xm5"), tokens("WH-1000XM5").toList())
    }

    @Test
    fun exactBeatsFamily() {
        val phone = Products.product("Samsung Galaxy S23 Ultra", ThingKind.PHONE)
        assertEquals(1f, match(phone, "Galaxy S23 Ultra stand"))
        assertEquals(1f, match(phone, "Case for S23 Ultra"))
        assertEquals(0.4f, match(phone, "Galaxy S23 case"))
        assertEquals(0f, match(phone, "Galaxy S24 Ultra stand"))

        // A plain S23 isn't an S23 Ultra: there it is only the family.
        val s23 = Products.product("Galaxy S23", ThingKind.PHONE)
        assertEquals(0.4f, match(s23, "Galaxy S23 Ultra stand"))
        assertEquals(1f, match(s23, "Galaxy S23 holder"))

        val watch = Products.product("Galaxy Watch 7", ThingKind.GEAR)
        assertEquals(1f, match(watch, "Galaxy Watch7 charger stand"))
        assertEquals(0.4f, match(watch, "Galaxy Watch 4 band"))

        val deck = Products.product("Steam Deck", ThingKind.GEAR)
        assertEquals(1f, match(deck, "Steam Deck dock"))
        assertEquals(0.4f, match(deck, "Steam Deck OLED case"))

        // "Switch 2" gets no family of "switch": a light switch isn't a console.
        val sw = Products.product("Switch 2", ThingKind.GEAR)
        assertEquals(1f, match(sw, "Nintendo Switch 2 dock"))
        assertEquals(0f, match(sw, "Light switch cover"))
        assertEquals(0f, match(sw, "Switch OLED dock"))
    }

    @Test
    fun bambuTable() {
        val p2s = Products.ofPrinter("N7")
        assertEquals("P2S", p2s.name)
        assertEquals(1f, match(p2s, "Bambu Lab P2S filament guide"))
        assertEquals(0f, match(p2s, "P1S top glass"))
        val x1c = Products.ofPrinter("BL-P001")
        assertEquals(1f, match(x1c, "X1C nozzle holder"))
        assertEquals(1f, match(x1c, "X1 Carbon poop chute"))
        assertEquals(0.4f, match(x1c, "X1E enclosure fan"))

        val pro = Products.ofAms("AMS 2 Pro")
        assertEquals(1f, match(pro, "AMS 2 Pro riser"))
        assertEquals(0.4f, match(pro, "AMS lite holder"))
        val ams = Products.ofAms("AMS")
        assertEquals(1f, match(ams, "AMS riser"))
        assertEquals(0.4f, match(ams, "AMS lite spool holder"))
        assertEquals(0.4f, match(ams, "AMS 2 Pro riser"))

        assertEquals("256", Products.sizeClass("N7"))
        assertEquals(Products.sizeClass("C12"), Products.sizeClass("N7"))
        assertEquals("180", Products.sizeClass("N1"))
        assertNull(Products.sizeClass("nope"))
    }

    @Test
    fun bluetoothNamesAreCleaned() {
        assertEquals("Galaxy Watch7", Products.cleanBluetooth("Galaxy Watch7 (A1B2) LE"))
        assertEquals("JBL Flip 5", Products.cleanBluetooth("JBL Flip 5-C3D4"))
        assertEquals("Galaxy Buds2 Pro", Products.cleanBluetooth("Galaxy Buds2 Pro (A1B2)"))
        assertEquals("Xbox Wireless Controller", Products.cleanBluetooth("Xbox Wireless Controller"))
        assertEquals("My Car", Products.cleanBluetooth("My Car 00:11:22:33:44:55"))
        assertNull(Products.cleanBluetooth("AA:BB:CC:11:22:33"))
        assertNull(Products.cleanBluetooth("(1234)"))
        // Matched word by word, like any name.
        val watch = Products.product(Products.cleanBluetooth("Galaxy Watch7 (A1B2) LE")!!, ThingKind.BLUETOOTH)
        assertEquals(1f, match(watch, "Galaxy Watch 7 charging dock"))
    }

    private val mine = TasteThings(
        printers = listOf(TastePrinter("N7", 0.4)),
        amsSlots = 4,
        spoolTypes = setOf("PLA Basic", "PETG HF"),
    )

    private fun fitOf(item: TasteItem, things: TasteThings = mine, settings: TasteSettings = TasteSettings()) =
        FitContext(things, settings).also { it.fit(item) }

    private fun withProfiles(vararg ps: TastePrintProfile, raw: Boolean = false) =
        item("f1", "Thing", details = TasteDetails(ps.toList(), rawFiles = raw))

    @Test
    fun printerFit() {
        val exact = fitOf(withProfiles(TastePrintProfile("N7", nozzle = 0.4, colours = 4, filamentTypes = listOf("PLA"))))
        assertEquals(1f, exact.printer)
        assertEquals(0.3f, exact.ams)
        assertEquals(0.3f, exact.filament)
        assertEquals(1.6f, exact.total, 1e-6f)
        assertEquals(0, exact.exactPrinter)
        // Said to suit it (other compatibility) counts as made for it.
        assertEquals(1f, fitOf(withProfiles(TastePrintProfile("C12", otherPrinterCodes = listOf("N7")))).printer)
        // Same build size, or your model with another nozzle: 0.6.
        assertEquals(0.6f, fitOf(withProfiles(TastePrintProfile("C12", nozzle = 0.4))).printer)
        assertEquals(0.6f, fitOf(withProfiles(TastePrintProfile("N7", nozzle = 0.6))).printer)
        // Another size: nothing, unless the raw files are there to slice.
        assertEquals(0f, fitOf(withProfiles(TastePrintProfile("N1"))).printer)
        assertEquals(0.3f, fitOf(withProfiles(TastePrintProfile("N1"), raw = true)).printer)
        assertEquals(0.3f, fitOf(withProfiles(raw = true)).printer)
        // The best profile is the one that counts.
        assertEquals(1f, fitOf(withProfiles(TastePrintProfile("N1"), TastePrintProfile("N7"))).printer)
    }

    @Test
    fun amsAndFilamentFit() {
        // 4 slots + the external spool = 5 colours.
        assertEquals(0.3f, fitOf(withProfiles(TastePrintProfile("N7", colours = 5))).ams)
        assertEquals(-0.5f, fitOf(withProfiles(TastePrintProfile("N7", colours = 6))).ams)
        assertEquals(-0.5f, fitOf(withProfiles(TastePrintProfile("N7", colours = 2)), mine.copy(amsSlots = 0)).ams)
        // PLA Matte is PLA; TPU you have none of.
        assertEquals(0.3f, fitOf(withProfiles(TastePrintProfile("N7", filamentTypes = listOf("PLA Matte", "PETG")))).filament)
        assertEquals(-0.3f, fitOf(withProfiles(TastePrintProfile("N7", filamentTypes = listOf("PLA", "TPU 95A")))).filament)
        assertEquals(-0.3f, fitOf(withProfiles(TastePrintProfile("N7", filamentTypes = listOf("PLA-CF")))).filament)
    }

    @Test
    fun stageOneFitComesFromTheSearchFilters() {
        val forP2s = item("s1", "Thing", fetchedWith = FetchedWith(printerCodes = setOf("N7")))
        assertEquals(1f, fitOf(forP2s).printer)
        val forP1s = item("s2", "Thing", fetchedWith = FetchedWith(printerCodes = setOf("C12")))
        assertEquals(0.6f, fitOf(forP1s).printer)
        assertEquals(0f, fitOf(item("s3", "Thing")).total)
        val multi = item("s4", "Thing", fetchedWith = FetchedWith(multiColour = true))
        assertEquals(-0.5f, fitOf(multi, mine.copy(amsSlots = 0)).ams)
        assertEquals(0f, fitOf(multi).ams)
        assertEquals(0.3f, fitOf(item("s5", "Thing", fetchedWith = FetchedWith(multiColour = false))).ams)
    }

    @Test
    fun switchedOffThingsDontCount() {
        val model = withProfiles(TastePrintProfile("N7", nozzle = 0.4, colours = 9, filamentTypes = listOf("TPU")))
        val off = TasteSettings().withThing(ThingSwitch.PRINTERS, false).withThing(ThingSwitch.AMS, false).withThing(ThingSwitch.SPOOLS, false)
        val f = fitOf(model, settings = off)
        assertEquals(0f, f.printer)
        assertEquals(0f, f.ams)
        assertEquals(0f, f.filament)

        // Products from things: each kind only with its switch; Bluetooth off by default.
        val things = TasteThings(
            printers = listOf(TastePrinter("N7")), ams = listOf("AMS 2 Pro"), cams = listOf("Galaxy S9+"),
            phone = "Galaxy S23 Ultra", bluetooth = listOf("Galaxy Watch7 (A1B2) LE"),
        )
        val all = productsOf(things, listOf("Steam Deck"), TasteSettings()).map { it.kind }.toSet()
        assertEquals(setOf(ThingKind.PRINTER, ThingKind.AMS, ThingKind.CAM, ThingKind.PHONE, ThingKind.GEAR), all)
        val withBt = productsOf(things, listOf("Steam Deck"), TasteSettings().withThing(ThingSwitch.BLUETOOTH, true))
        assertEquals("Galaxy Watch7", withBt.single { it.kind == ThingKind.BLUETOOTH }.name)
        for (t in ThingSwitch.entries) {
            val kinds = productsOf(things, listOf("Steam Deck"), TasteSettings().withThing(ThingSwitch.BLUETOOTH, true).withThing(t, false)).map { it.kind }
            val gone = ThingKind.entries.filter { it.switch == t }
            for (k in gone) assertEquals(false, k in kinds, "$t off still gives $k")
        }
    }
}
