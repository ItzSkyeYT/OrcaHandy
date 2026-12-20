package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.AmsKind
import dev.skye.orcahandy.core.AmsOption
import dev.skye.orcahandy.core.BridgePrinterGateway
import dev.skye.orcahandy.core.FilamentChange
import dev.skye.orcahandy.core.FilamentCommand
import dev.skye.orcahandy.core.FilamentIds
import dev.skye.orcahandy.core.FilamentParams
import dev.skye.orcahandy.core.FilamentPlanner
import dev.skye.orcahandy.core.FilamentStep
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterRepository
import dev.skye.orcahandy.core.SlotRef
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.render
import java.net.InetAddress
import java.net.Socket
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Made-up tag ids; the shape is a real P2S report (AMS 2 Pro, firmware 01.03.00.00). */
internal object P2sLikeReport {
    private fun tray(id: Int, type: String, name: String, color: String, remain: Int, low: Int, high: Int, dry: Int) =
        """{"id":"$id","tray_type":"$type","tray_sub_brands":"$name","tray_info_idx":"${if (type == "PLA") "GFA00" else "GFG00"}",""" +
            """"tray_color":"$color","cols":["$color"],"ctype":2,"remain":$remain,"nozzle_temp_min":"$low","nozzle_temp_max":"$high",""" +
            """"tag_uid":"10000000000001${id}0","tray_uuid":"0000000000000000000000000000000$id","tray_weight":"1000",""" +
            """"drying_temp":"$dry","drying_time":"8","xcam_info":"000000000000000000000000","state":11}"""

    fun ams(trayNow: String = "255") =
        """"ams":{"ams":[{"id":"0","info":"10001003","humidity":"2","humidity_raw":"43","temp":"24.7","dry_time":0,""" +
            """"dry_setting":{"dry_duration":-1,"dry_filament":"","dry_temperature":-1},"tray":[""" +
            listOf(
                tray(0, "PLA", "PLA Basic", "000000FF", 100, 190, 230, 55),
                tray(1, "PLA", "PLA Basic", "0A2989FF", 21, 190, 230, 55),
                tray(2, "PLA", "PLA Basic", "C12E1FFF", 89, 190, 230, 55),
                tray(3, "PETG", "PETG Basic", "000000FF", 100, 230, 260, 65),
            ).joinToString(",") +
            """]}],"ams_exist_bits":"1","tray_exist_bits":"f","tray_is_bbl_bits":"f","tray_now":"$trayNow","tray_tar":"255",""" +
            """"insert_flag":true,"power_on_flag":false,"version":314}"""

    const val EXTERNAL =
        """"vir_slot":[{"id":"255","tray_type":"","tray_color":"FFFFFF00","remain":0,"tag_uid":"0000000000000000",""" +
            """"tray_uuid":"00000000000000000000000000000000","nozzle_temp_min":"0","nozzle_temp_max":"0"}]"""

    fun extruder(snow: Int = 0xFFFF, info: Int = 1032, state: Long = 1, star: Int = 0xFFFF, stat: Int = 0) =
        """"device":{"extruder":{"info":[{"id":0,"info":$info,"snow":$snow,"spre":65535,"star":$star,"stat":$stat,"temp":19}],"state":$state}}"""

    fun full(snow: Int = 0xFFFF, info: Int = 1032, state: Long = 1, star: Int = 0xFFFF, stat: Int = 0) =
        """{"gcode_state":"IDLE","cfg":"489205FDA19","fun":"64039FD1B3FF9CB7","hw_switch_state":2,"ams_status":0,""" +
            ams() + "," + EXTERNAL + "," + extruder(snow, info, state, star, stat) + "}"
}

class BambuFilamentTest {
    private fun read(json: String) = BambuFilament.read((StrictJsonParser.parse(json, 64) as JsonValue.Obj).fields)

    @Test
    fun aP2sAmsReadsAsBambuStudioShowsIt() {
        val filament = read(P2sLikeReport.full())!!
        val unit = filament.units.single()
        assertEquals(0, unit.id)
        assertEquals(AmsKind.AMS_2_PRO, unit.kind)
        assertEquals(43, unit.humidityPercent)
        assertEquals("the printer's 2 is Bambu's apps' 4 of 5", 4, unit.humidityLevel)
        assertEquals(24.7, unit.temperatureCelsius!!, 0.0)
        assertFalse(unit.isDrying)
        assertEquals(listOf(0, 1, 2, 3), unit.slots.map { it.slot.slotId })
        val a2 = unit.slots[1]
        assertEquals("PLA", a2.type)
        assertEquals("PLA Basic", a2.name)
        assertEquals("GFA00", a2.filamentId)
        assertEquals("0A2989FF", a2.color)
        assertEquals("one colour is not a multi-colour spool", emptyList<String>(), a2.colors)
        assertEquals(21, a2.remainPercent)
        assertEquals(190, a2.nozzleMinCelsius)
        assertEquals(230, a2.nozzleMaxCelsius)
        assertEquals(210, a2.loadCelsius)
        assertTrue(a2.rfid)
        assertEquals(1000, a2.weightGrams)
        assertEquals(55, a2.dryingCelsius)
        assertEquals(8, a2.dryingHours)
        assertEquals(true, a2.present)
        assertEquals(65, unit.slots[3].dryingCelsius)

        val external = filament.external.single()
        assertEquals(SlotRef(FilamentIds.EXTERNAL_MAIN, 0), external.slot)
        assertFalse(external.isSet)
        assertNull("an unset slot has no colour", external.color)
        assertNull(external.remainPercent)
        assertFalse(external.rfid)

        assertNull("snow 0xFFFF: nothing loaded", filament.loaded)
        assertEquals(false, filament.nozzleHasFilament)
        assertNull(filament.change)
        assertFalse(filament.legacyProtocol)
        assertEquals(
            mapOf(
                AmsOption.READ_ON_INSERT to true,
                AmsOption.READ_ON_STARTUP to false,
                AmsOption.ESTIMATE_REMAIN to true,
                AmsOption.AUTO_REFILL to true,
            ),
            filament.options,
        )
    }

    @Test
    fun theLoadedSlotComesFromTheNozzle() {
        assertEquals(SlotRef(0, 2), read(P2sLikeReport.full(snow = 0x0002, info = 1034))!!.loaded)
        assertEquals(true, read(P2sLikeReport.full(snow = 0x0002, info = 1034))!!.nozzleHasFilament)
        assertEquals(SlotRef(255, 0), read(P2sLikeReport.full(snow = 0xFF00, info = 1034))!!.loaded)
        assertEquals(SlotRef(1, 3), read(P2sLikeReport.full(snow = 0x0103))!!.loaded)
    }

    @Test
    fun aLoadInProgressShowsItsStep() {
        // extruder.state bit 19: busy changing filament; star: the target (A2); stat: the step (5, pushing).
        val busy = read(P2sLikeReport.full(state = 1L or (1L shl 19), star = 0x0001, stat = 0x05))!!
        assertEquals(FilamentChange(loading = true, target = SlotRef(0, 1), step = FilamentStep.PUSHING), busy.change)
        val unloading = read(P2sLikeReport.full(snow = 0x0002, state = 1L or (1L shl 19), star = 0xFFFF, stat = 0x04))!!
        assertEquals(FilamentChange(loading = false, target = null, step = FilamentStep.PULLING_BACK), unloading.change)
    }

    @Test
    fun amsStatusAloneAlsoMeansChangingFilament() {
        // Bambu Studio also counts ams_status's main status 1, whatever extruder.state bit 19 says.
        val busy = read(P2sLikeReport.full(snow = 0x0002, star = 0xFFFF, stat = 0x03).replace(""""ams_status":0""", """"ams_status":${0x0103}"""))!!
        assertEquals(FilamentChange(loading = false, target = null, step = FilamentStep.CUTTING), busy.change)
    }

    @Test
    fun aUnitUpdateWithoutTraysKeepsTheSpools() {
        val full = StrictJsonParser.parse(P2sLikeReport.full(), 64) as JsonValue.Obj
        val update = StrictJsonParser.parse("""{"ams":{"ams":[{"id":"0","humidity_raw":"50"}]}}""", 64) as JsonValue.Obj
        val merged = BambuFilament.read(BambuReport.merge(full, update).fields)!!
        assertEquals(50, merged.units.single().humidityPercent)
        assertEquals("the spools stay", 4, merged.units.single().slots.size)
        val trays = StrictJsonParser.parse("""{"ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"PETG"}]}]}}""", 64) as JsonValue.Obj
        assertEquals("a tray list replaces the old one", 1, BambuFilament.read(BambuReport.merge(full, trays).fields)!!.units.single().slots.size)
        val gone = StrictJsonParser.parse("""{"ams":{"ams":[]}}""", 64) as JsonValue.Obj
        assertTrue("a unit left out is gone", BambuFilament.read(BambuReport.merge(full, gone).fields)!!.units.isEmpty())
    }

    @Test
    fun olderFirmwareSaysItInTrayNowAndAmsStatus() {
        val legacy = read(
            """{"gcode_state":"IDLE","hw_switch_state":1,"ams_status":${0x0103},"home_flag":${(1 shl 7) or (1 shl 10)},""" +
                P2sLikeReport.ams(trayNow = "5").replace(""""tray_tar":"255"""", """"tray_tar":"6"""") +
                ""","vt_tray":{"id":"254","tray_type":"PETG","tray_color":"FF0000FF","remain":-1,"tag_uid":"0000000000000000"}}""",
        )!!
        assertTrue(legacy.legacyProtocol)
        assertEquals(SlotRef(1, 1), legacy.loaded)
        assertEquals(true, legacy.nozzleHasFilament)
        assertEquals(FilamentChange(loading = true, target = SlotRef(1, 2), step = FilamentStep.CUTTING), legacy.change)
        assertEquals(SlotRef(254, 0), legacy.external.single().slot)
        assertEquals("PETG", legacy.external.single().type)
        assertNull("nothing measures an external spool", legacy.external.single().remainPercent)
        val set = read("""{"vir_slot":[{"id":"255","tray_type":"PETG","tray_color":"0ACC38FF","remain":0}]}""")!!
        assertNull("its 0 % is no reading", set.external.single().remainPercent)
        assertEquals(true, legacy.options[AmsOption.ESTIMATE_REMAIN])
        assertEquals(true, legacy.options[AmsOption.AUTO_REFILL])
        assertEquals(true, legacy.options[AmsOption.READ_ON_INSERT])
    }

    @Test
    fun aPrinterWithoutAmsOrSpoolSaysNothing() {
        assertNull(read("""{"gcode_state":"IDLE","mc_percent":0}"""))
    }

    @Test
    fun missingSpoolsAndBadFieldsAreLeftOut() {
        val filament = read(
            """{"ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"PLA","tray_color":"nonsense"},{"id":"9"}]},{"id":"7"}],"tray_exist_bits":"1"}}""",
        )!!
        assertEquals("unit 7 doesn't exist", listOf(0), filament.units.map { it.id })
        assertEquals("slot 9 doesn't exist", 1, filament.units.single().slots.size)
        assertNull(filament.units.single().slots.single().color)
        assertEquals(true, filament.units.single().slots.single().present)
    }

    // ---------------------------------------------------------------- Bambu's messages

    private fun message(type: String, params: FilamentParams) = BambuFilament.message(FilamentPlanner.Plan.Send(type, params)).render()

    @Test
    fun loadsAreNumberedAsBambuStudioNumbersThem() {
        assertEquals(
            """{"command":"ams_change_filament","curr_temp":210,"tar_temp":245,"ams_id":0,"target":1,"slot_id":1}""",
            message(FilamentPlanner.LOAD, FilamentParams(amsId = 0, slotId = 1, currentCelsius = 210, targetCelsius = 245)),
        )
        fun target(ams: Int, slot: Int) =
            Regex(""""target":(\d+)""").find(message(FilamentPlanner.LOAD, FilamentParams(amsId = ams, slotId = slot)))!!.groupValues[1].toInt()
        assertEquals("A1: the unit id", 0, target(0, 0))
        assertEquals("B1", 4, target(1, 0))
        assertEquals("D4", 15, target(3, 3))
        assertEquals("HT-A", 128, target(128, 0))
        assertEquals("external", 255, target(255, 0))
        assertEquals(
            """{"command":"ams_change_filament","curr_temp":210,"tar_temp":210,"ams_id":0,"target":255,"slot_id":255}""",
            message(FilamentPlanner.UNLOAD, FilamentParams(amsId = 0)),
        )
    }

    @Test
    fun theOtherMessagesMatchBambuStudio() {
        assertEquals(
            """{"command":"ams_filament_setting","ams_id":255,"slot_id":0,"tray_id":254,"tray_info_idx":"GFL99","setting_id":"GFSL99",""" +
                """"tray_color":"FF0000FF","nozzle_temp_min":190,"nozzle_temp_max":230,"tray_type":"PLA"}""",
            message(
                FilamentPlanner.SET_SLOT,
                FilamentParams(amsId = 255, slotId = 0, filamentId = "GFL99", settingId = "GFSL99", trayType = "PLA", color = "FF0000FF",
                    nozzleMinCelsius = 190, nozzleMaxCelsius = 230),
            ),
        )
        assertEquals(
            """{"command":"ams_get_rfid","ams_id":0,"slot_id":2,"mode":0}""",
            message(FilamentPlanner.READ_RFID, FilamentParams(amsId = 0, slotId = 2, legacy = false)),
        )
        assertEquals(
            """{"command":"gcode_line","param":"M620 R6 \n"}""".replace("\n", "\\n"),
            message(FilamentPlanner.READ_RFID, FilamentParams(amsId = 1, slotId = 2, legacy = true)),
        )
        assertEquals(
            """{"command":"ams_filament_drying","ams_id":0,"zone_id":0,"mode":1,"filament":"PLA","temp":55,"duration":8,"humidity":0,""" +
                """"rotate_tray":false,"cooling_temp":45,"close_power_conflict":false}""",
            message(FilamentPlanner.START_DRYING, FilamentParams(amsId = 0, celsius = 55, hours = 8, filamentType = "PLA", coolingCelsius = 45)),
        )
        assertEquals(
            """{"command":"ams_user_setting","ams_id":-1,"startup_read_option":false,"tray_read_option":true,"calibrate_remain_flag":true}""",
            message(FilamentPlanner.USER_SETTING, FilamentParams(readOnInsert = true, readOnStartup = false, estimateRemain = true)),
        )
        assertEquals(
            """{"command":"print_option","auto_switch_filament":false}""",
            message(FilamentPlanner.AUTO_REFILL, FilamentParams(on = false)),
        )
    }
}

class BambuLanFilamentTest {
    private val printer = FakeBambuPrinter().apply { gcodeState = "IDLE" }
    private val config = LanPrinterConfig(id = "lan-printer-1", name = "Workshop P2S", host = "127.0.0.1", serial = printer.serial, accessCode = printer.accessCode)
    private val printerId = PrinterId(config.id)
    private val transport = BambuLanTransport(
        listOf(config),
        BambuLanTransport.Connector { cfg ->
            MqttConnection(
                openSocket = { Socket(InetAddress.getLoopbackAddress(), printer.port) },
                clientId = "test",
                username = "bblp",
                password = cfg.accessCode.toByteArray(),
                keepAliveSeconds = 2,
            )
        },
        timing = BambuLanTransport.Timing(reconnectBackoffMs = listOf(100L), afterDropMs = 100, heartbeatMs = 200, commandAckMs = 700),
    )
    private val gateway = BridgePrinterGateway(transport, requestTimeoutMs = 3_000)
    private val repository = PrinterRepository(gateway)

    @After
    fun cleanUp() {
        repository.close()
        gateway.close()
        printer.close()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for $what")
            Thread.sleep(20)
        }
    }

    private fun withP2sAms() {
        gateway.start()
        waitFor("a status") { repository.snapshot().statuses[printerId] != null }
        printer.sendPartial(""""gcode_state":"IDLE","cfg":"489205FDA19",""" + P2sLikeReport.ams() + "," + P2sLikeReport.EXTERNAL + "," + P2sLikeReport.extruder())
        waitFor("the AMS") { repository.snapshot().statuses[printerId]?.filament?.units?.singleOrNull()?.kind == AmsKind.AMS_2_PRO }
    }

    private fun published(command: String) = printer.commands.filter { (it.fields["command"] as? JsonValue.Str)?.value == command }

    @Test
    fun theAmsReachesTheApp() {
        withP2sAms()
        val filament = repository.snapshot().statuses.getValue(printerId).filament!!
        assertEquals(4, filament.units.single().slots.size)
        assertEquals(21, filament.units.single().slots[1].remainPercent)
        assertEquals(1, filament.external.size)
    }

    @Test
    fun aLoadGoesOutAsBambuStudiosMessage() = runBlocking {
        withP2sAms()
        val result = gateway.send(FilamentCommand.Load(printerId, SlotRef(0, 1)))
        assertTrue(result.message, result.accepted)
        val sent = published("ams_change_filament").single().fields
        assertEquals(JsonValue.Num("1"), sent["target"])
        assertEquals(JsonValue.Num("1"), sent["slot_id"])
        assertEquals(JsonValue.Num("0"), sent["ams_id"])
        assertEquals("nothing loaded: the printer picks", JsonValue.Num("-1"), sent["tar_temp"])
    }

    @Test
    fun whilePrintingNothingIsSentAndTheReasonIsBambus() = runBlocking {
        withP2sAms()
        printer.sendPartial(""""gcode_state":"RUNNING"""")
        waitFor("printing") { repository.snapshot().statuses[printerId]?.state == dev.skye.orcahandy.core.PrinterState.PRINTING }
        val result = gateway.send(FilamentCommand.Load(printerId, SlotRef(0, 1)))
        assertFalse(result.accepted)
        assertEquals("Not while it's printing.", result.message)
        assertTrue(published("ams_change_filament").isEmpty())
    }

    @Test
    fun aWarmChamberRefusalIsExplained() = runBlocking {
        withP2sAms()
        printer.echoExtra = ""","errno":-2,"soft_temp":45"""
        val result = gateway.send(FilamentCommand.Load(printerId, SlotRef(0, 3)))
        assertFalse(result.accepted)
        assertTrue(result.message!!, result.message!!.startsWith("Chamber too warm"))
    }

    @Test
    fun anAmsSettingKeepsTheOthersAsTheyAre() = runBlocking {
        withP2sAms()
        assertTrue(gateway.send(FilamentCommand.SetOption(printerId, AmsOption.READ_ON_STARTUP, true)).accepted)
        val sent = published("ams_user_setting").single().fields
        assertEquals(JsonValue.Bool(true), sent["startup_read_option"])
        assertEquals(JsonValue.Bool(true), sent["tray_read_option"])
        assertEquals(JsonValue.Bool(true), sent["calibrate_remain_flag"])
    }
}
