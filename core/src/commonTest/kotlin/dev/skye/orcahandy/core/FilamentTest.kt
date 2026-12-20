package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class FilamentTest {
    private val printer = PrinterId("p1")
    private val a1 = SlotRef(0, 0)
    private val a2 = SlotRef(0, 1)
    private val a4 = SlotRef(0, 3)
    private val ext = SlotRef(FilamentIds.EXTERNAL_MAIN, 0)

    /** Like a P2S with an AMS 2 Pro: four spools (A4 empty here), an empty external spool. */
    private fun ams(loaded: SlotRef? = null, change: FilamentChange? = null, a4Present: Boolean = false) = FilamentStatus(
        units = listOf(
            AmsUnit(
                id = 0,
                kind = AmsKind.AMS_2_PRO,
                humidityPercent = 43,
                slots = listOf(
                    FilamentSlot(a1, present = true, type = "PLA", nozzleMinCelsius = 190, nozzleMaxCelsius = 230, rfid = true),
                    FilamentSlot(a2, present = true, type = "PETG", nozzleMinCelsius = 230, nozzleMaxCelsius = 260, rfid = false),
                    FilamentSlot(SlotRef(0, 2), present = true, type = "PLA"),
                    FilamentSlot(a4, present = a4Present),
                ),
            ),
        ),
        external = listOf(FilamentSlot(ext, type = "TPU", nozzleMinCelsius = 200, nozzleMaxCelsius = 250)),
        loaded = loaded,
        nozzleHasFilament = loaded != null,
        change = change,
        options = mapOf(AmsOption.READ_ON_INSERT to true, AmsOption.READ_ON_STARTUP to false, AmsOption.ESTIMATE_REMAIN to true),
    )

    // ---------------------------------------------------------------- Bambu's rules

    @Test
    fun loadingFollowsBambuStudiosRules() {
        val idle = PrinterState.IDLE
        assertNull(FilamentRules.loadProblem(idle, ams(), a1))
        assertNull(FilamentRules.loadProblem(PrinterState.FINISHED, ams(), a1), "finished counts as idle")
        assertEquals("Not while it's printing.", FilamentRules.loadProblem(PrinterState.PRINTING, ams(), a1))
        assertEquals("Not while it's printing.", FilamentRules.loadProblem(PrinterState.PREPARING, ams(), a1), "preparing is printing too")
        assertNotNull(FilamentRules.loadProblem(PrinterState.PAUSED, ams(), a1), "paused: AMS slots no")
        assertNull(FilamentRules.loadProblem(PrinterState.PAUSED, ams(), ext), "paused: the external spool yes")
        assertEquals("That slot is empty.", FilamentRules.loadProblem(idle, ams(), a4))
        assertEquals("That spool is already loaded.", FilamentRules.loadProblem(idle, ams(loaded = a1), a1))
        assertNotNull(FilamentRules.loadProblem(idle, ams(change = FilamentChange(true, a2)), a1), "not while it changes filament")
        assertNotNull(FilamentRules.loadProblem(idle, null, a1), "not before the first report")
        assertNotNull(FilamentRules.loadProblem(PrinterState.UNKNOWN, ams(), a1), "not before the state is known")
    }

    @Test
    fun unloadingTakesOnlyWhatIsLoaded() {
        assertEquals("Nothing is loaded.", FilamentRules.unloadProblem(PrinterState.IDLE, ams()))
        assertNull(FilamentRules.unloadProblem(PrinterState.IDLE, ams(loaded = a2)))
        assertNotNull(FilamentRules.unloadProblem(PrinterState.PAUSED, ams(loaded = a2)), "paused with an AMS spool in")
        assertNull(FilamentRules.unloadProblem(PrinterState.PAUSED, ams(loaded = ext)), "paused with the external spool in")
        // Filament felt in the nozzle with no slot known: unloaded as the external spool, as Studio does.
        val unknown = ams().copy(nozzleHasFilament = true)
        assertNull(FilamentRules.unloadProblem(PrinterState.IDLE, unknown))
        assertEquals(ext, unknown.unloadFrom)
    }

    @Test
    fun bambuSpoolsAreReadOnlyButCanBeCleared() {
        assertNotNull(FilamentRules.editProblem(PrinterState.IDLE, ams(), a1))
        assertNull(FilamentRules.editProblem(PrinterState.IDLE, ams(), a2))
        assertNull(FilamentRules.clearProblem(PrinterState.IDLE, ams(), a1))
        assertEquals("Not during a print.", FilamentRules.editProblem(PrinterState.PAUSED, ams(), ext))
    }

    @Test
    fun aTagIsReadOnlyWithNothingLoaded() {
        assertNull(FilamentRules.rfidProblem(PrinterState.IDLE, ams(), a1))
        assertNotNull(FilamentRules.rfidProblem(PrinterState.IDLE, ams(loaded = a2), a1))
        assertNotNull(FilamentRules.rfidProblem(PrinterState.IDLE, ams(), ext), "the external holder has no reader")
        assertNotNull(FilamentRules.rfidProblem(PrinterState.IDLE, ams(), a4))
    }

    @Test
    fun dryingStaysWithinWhatTheUnitCanDo() {
        assertNull(FilamentRules.dryingProblem(ams(), 0, 55, 8))
        assertEquals("AMS A dries at 45 to 65 °C.", FilamentRules.dryingProblem(ams(), 0, 70, 8))
        assertNotNull(FilamentRules.dryingProblem(ams(), 0, 55, 0))
        val old = ams().copy(units = ams().units.map { it.copy(kind = AmsKind.AMS) })
        assertEquals("AMS A can't dry filament.", FilamentRules.dryingProblem(old, 0, 55, 8))
        val ht = FilamentStatus(units = listOf(AmsUnit(128, AmsKind.AMS_HT)))
        assertNull(FilamentRules.dryingProblem(ht, 128, 80, 4), "an AMS HT dries hotter")
    }

    // ---------------------------------------------------------------- bounds

    @Test
    fun malformedActionsAreRefusedBeforeAnything() {
        assertNotNull(FilamentCommand.Load(printer, SlotRef(4, 0)).validationProblem())
        assertNotNull(FilamentCommand.Load(printer, SlotRef(0, 4)).validationProblem())
        assertNotNull(FilamentCommand.Load(printer, SlotRef(128, 1)).validationProblem(), "HT units have one slot")
        assertNull(FilamentCommand.Load(printer, SlotRef(128, 0)).validationProblem())
        assertNull(FilamentCommand.Load(printer, ext).validationProblem())
        val good = FilamentSetting("GFL99", "GFSL99", "PLA", "FF0000FF", 190, 230)
        assertNull(FilamentCommand.SetSlot(printer, a2, good).validationProblem())
        for (bad in listOf(
            good.copy(color = "red"),
            good.copy(color = "ff0000ff"),
            good.copy(filamentId = ""),
            good.copy(filamentId = "GF\"L"),
            good.copy(type = "PLA;rm -rf"),
            good.copy(nozzleMinCelsius = 240, nozzleMaxCelsius = 200),
            good.copy(nozzleMaxCelsius = 400),
        )) {
            assertNotNull(FilamentCommand.SetSlot(printer, a2, bad).validationProblem(), "$bad must be refused")
        }
        assertNotNull(FilamentCommand.StartDrying(printer, 0, 95, 8, "PLA", 45).validationProblem())
        assertNotNull(FilamentCommand.StartDrying(printer, 255, 55, 8, "PLA", 45).validationProblem())
        assertNotNull(FilamentCommand.ReadRfid(printer, ext).validationProblem())
        // The contract check every gateway runs.
        assertNotNull((FilamentCommand.Load(printer, SlotRef(9, 9)) as PrinterCommand).validationProblem())
    }

    // ---------------------------------------------------------------- the planner

    @Test
    fun aLoadCarriesBambuStudiosTemperatures() {
        val first = FilamentPlanner.plan(FilamentCommand.Load(printer, a2), PrinterState.IDLE, ams()) as FilamentPlanner.Plan.Send
        assertEquals(-1, first.params.currentCelsius, "nothing loaded: the printer picks")
        assertEquals(-1, first.params.targetCelsius)

        val swap = FilamentPlanner.plan(FilamentCommand.Load(printer, a2), PrinterState.IDLE, ams(loaded = a1)) as FilamentPlanner.Plan.Send
        assertEquals(FilamentPlanner.LOAD, swap.type)
        assertEquals(210, swap.params.currentCelsius, "the old spool's middle, to cut it")
        assertEquals(245, swap.params.targetCelsius, "the new spool's middle")
        assertEquals(0, swap.params.amsId)
        assertEquals(1, swap.params.slotId)

        val external = FilamentPlanner.plan(FilamentCommand.Load(printer, ext), PrinterState.IDLE, ams()) as FilamentPlanner.Plan.Send
        assertEquals(225, external.params.currentCelsius)
        assertEquals(225, external.params.targetCelsius)
    }

    @Test
    fun refusalsComeBackInBambusWords() {
        val refused = FilamentPlanner.plan(FilamentCommand.Load(printer, a1), PrinterState.PRINTING, ams())
        assertEquals(FilamentPlanner.Plan.Refuse("Not while it's printing."), refused)
        val unload = FilamentPlanner.plan(FilamentCommand.Unload(printer), PrinterState.IDLE, ams(loaded = a2)) as FilamentPlanner.Plan.Send
        assertEquals(0, unload.params.amsId)
    }

    @Test
    fun clearingSendsBambuStudiosReset() {
        val clear = FilamentPlanner.plan(FilamentCommand.ClearSlot(printer, a1), PrinterState.IDLE, ams()) as FilamentPlanner.Plan.Send
        assertEquals(FilamentPlanner.SET_SLOT, clear.type)
        assertEquals("", clear.params.filamentId)
        assertEquals("FFFFFF00", clear.params.color)
        assertEquals(0, clear.params.nozzleMaxCelsius)
    }

    @Test
    fun anAmsSettingKeepsTheOtherTwoAsReported() {
        val plan = FilamentPlanner.plan(
            FilamentCommand.SetOption(printer, AmsOption.READ_ON_STARTUP, true),
            PrinterState.PRINTING, // settings are allowed during a print
            ams(),
        ) as FilamentPlanner.Plan.Send
        assertEquals(FilamentPlanner.USER_SETTING, plan.type)
        assertEquals(true, plan.params.readOnStartup)
        assertEquals(true, plan.params.readOnInsert)
        assertEquals(true, plan.params.estimateRemain)
        val refill = FilamentPlanner.plan(FilamentCommand.SetOption(printer, AmsOption.AUTO_REFILL, false), PrinterState.IDLE, ams())
        assertEquals(FilamentPlanner.Plan.Send(FilamentPlanner.AUTO_REFILL, FilamentParams(on = false)), refill)
    }

    @Test
    fun aSecondSwitchKeepsTheFirstStillOnItsWay() {
        // The app shows READ_ON_STARTUP on (a change not yet reported); switching ESTIMATE_REMAIN must not undo it.
        val plan = FilamentPlanner.plan(
            FilamentCommand.SetOption(printer, AmsOption.ESTIMATE_REMAIN, false, others = mapOf(AmsOption.READ_ON_STARTUP to true, AmsOption.READ_ON_INSERT to true)),
            PrinterState.IDLE,
            ams(), // the printer still reports READ_ON_STARTUP off
        ) as FilamentPlanner.Plan.Send
        assertEquals(true, plan.params.readOnStartup)
        assertEquals(false, plan.params.estimateRemain)
    }

    @Test
    fun aLoadIsNotPlannedFromAnOldReport() {
        val stale = FilamentPlanner.plan(FilamentCommand.Load(printer, a2), PrinterState.IDLE, ams(), reportAgeMs = 31_000)
        assertEquals(FilamentPlanner.Plan.Refuse(FilamentPlanner.STALE_REPORT, staleReport = true), stale)
        assertTrue(FilamentPlanner.plan(FilamentCommand.Unload(printer), PrinterState.IDLE, ams(loaded = a2), reportAgeMs = 60_000) is FilamentPlanner.Plan.Refuse)
        assertTrue(FilamentPlanner.plan(FilamentCommand.Load(printer, a2), PrinterState.IDLE, ams(), reportAgeMs = 2_000) is FilamentPlanner.Plan.Send)
        assertTrue(FilamentPlanner.plan(FilamentCommand.ClearSlot(printer, a2), PrinterState.IDLE, ams(), reportAgeMs = 600_000) is FilamentPlanner.Plan.Send, "settings don't need it")
    }

    @Test
    fun anActionCanBeSentToTheAccountsCopy() {
        val twin = PrinterId("bambu-cloud:SERIAL")
        assertEquals(FilamentCommand.Load(twin, a2), FilamentCommand.Load(printer, a2).forPrinter(twin))
        assertEquals(twin, FilamentCommand.SetOption(printer, AmsOption.AUTO_REFILL, true).forPrinter(twin).printerId)
    }

    @Test
    fun dryingDuringAPrintIsLeftToThePrinter() {
        val plan = FilamentPlanner.plan(FilamentCommand.StartDrying(printer, 0, 50, 4, "PLA", 45), PrinterState.PRINTING, ams())
        assertTrue(plan is FilamentPlanner.Plan.Send)
    }

    // ---------------------------------------------------------------- the wire

    @Test
    fun theFilamentStatusSurvivesTheProtocol() {
        val status = ams(loaded = a2, change = FilamentChange(loading = true, target = a1, step = FilamentStep.PURGING)).copy(
            units = ams().units.map {
                it.copy(temperatureCelsius = 24.7, dryingMinutesLeft = 120, dryingCelsius = 55, humidityLevel = 2)
            },
            legacyProtocol = true,
        )
        val envelope = JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num("1"),
                "kind" to JsonValue.Str("event"),
                "type" to JsonValue.Str("status_changed"),
                "payload" to JsonValue.Obj(
                    linkedMapOf(
                        "printer_id" to JsonValue.Str("p1"),
                        "connection" to JsonValue.Str("CONNECTED"),
                        "state" to JsonValue.Str("IDLE"),
                        "filament" to FilamentWire.encodeStatus(status),
                        "observed_at_epoch_ms" to JsonValue.Num("1"),
                    ),
                ),
            ),
        ).render()
        val decoded = (GatewayEnvelopeDecoder.decodeEvent(envelope) as GatewayEvent.StatusChanged).status.filament
        assertEquals(status, decoded)
    }

    @Test
    fun aMalformedFilamentObjectIsAProtocolError() {
        val bad = """{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"p","connection":"CONNECTED",""" +
            """"state":"IDLE","observed_at_epoch_ms":0,"filament":{"units":[{"id":0,"kind":"AMS","slots":[{"ams_id":0,"slot_id":7}]}]}}}"""
        val event = GatewayEnvelopeDecoder.decodeEvent(bad)
        assertTrue(event is GatewayEvent.GatewayError)
        val color = bad.replace(""""slot_id":7""", """"slot_id":1,"color":"red"""")
        assertTrue(GatewayEnvelopeDecoder.decodeEvent(color) is GatewayEvent.GatewayError)
    }

    @Test
    fun everyActionRoundTripsThroughARequest() {
        val commands = listOf(
            FilamentCommand.Load(printer, a2),
            FilamentCommand.Unload(printer),
            FilamentCommand.SetSlot(printer, ext, FilamentSetting("GFL99", "", "PLA", "112233FF", 190, 230)),
            FilamentCommand.ClearSlot(printer, a1),
            FilamentCommand.ReadRfid(printer, a1),
            FilamentCommand.StartDrying(printer, 0, 55, 8, "PLA", 45),
            FilamentCommand.StopDrying(printer, 0),
            FilamentCommand.SetOption(printer, AmsOption.ESTIMATE_REMAIN, false),
            FilamentCommand.SetOption(printer, AmsOption.READ_ON_INSERT, true, others = mapOf(AmsOption.READ_ON_STARTUP to true)),
        )
        assertEquals(FilamentWire.REQUEST_TYPES.toSet(), commands.map(GatewayRequestEncoder::commandType).toSet())
        for (command in commands) {
            val json = GatewayRequestEncoder.command("r1", command)
            val envelope = GatewayEnvelopeDecoder.parseEnvelope(json)
            assertEquals(command, FilamentWire.command(envelope))
        }
    }

    @Test
    fun aBackendRefusesAnOutOfBoundsRequest() {
        val json = """{"version":1,"kind":"request","type":"load_filament","request_id":"r","payload":{"printer_id":"p","ams_id":9,"slot_id":0}}"""
        try {
            FilamentWire.command(GatewayEnvelopeDecoder.parseEnvelope(json))
            fail("an out-of-range slot must not pass")
        } catch (expected: GatewayProtocolException) {
            assertEquals("That slot doesn't exist.", expected.message)
        }
        val other = """{"version":1,"kind":"request","type":"pause","request_id":"r","payload":{"printer_id":"p"}}"""
        assertNull(FilamentWire.command(GatewayEnvelopeDecoder.parseEnvelope(other)))
    }

    @Test
    fun amsSettingsAreQueuedSettingsShownAtOnce() {
        val command = FilamentCommand.SetOption(printer, AmsOption.AUTO_REFILL, true)
        assertEquals("ams:auto_refill", CommandQueue.keyOf(command))
        assertEquals(1, command.wantedValue())
        assertNull(CommandQueue.keyOf(FilamentCommand.Load(printer, a1)), "loads are one-offs")
        val status = PrinterStatus(printer, ConnectionState.CONNECTED, PrinterState.IDLE, filament = ams(), observedAtEpochMs = 0)
        assertNull(status.reported("ams:auto_refill"))
        assertEquals(1, status.reported("ams:read_on_insert"))
        val shown = status.withWanted(mapOf("ams:auto_refill" to 1, "ams:read_on_insert" to 0))
        assertEquals(true, shown.filament!!.options[AmsOption.AUTO_REFILL])
        assertFalse(shown.filament!!.options[AmsOption.READ_ON_INSERT]!!)
    }

    @Test
    fun slotsAreNamedLikeBambusApps() {
        assertEquals("A1", FilamentIds.slotName(a1))
        assertEquals("B4", FilamentIds.slotName(SlotRef(1, 3)))
        assertEquals("HT-A", FilamentIds.slotName(SlotRef(128, 0)))
        assertEquals("Ext", FilamentIds.slotName(ext))
        assertEquals("Ext-L", FilamentIds.slotName(SlotRef(254, 0), twoExternal = true))
        assertEquals("AMS B", FilamentIds.unitName(1))
        assertEquals("AMS HT A", FilamentIds.unitName(128))
    }

    @Test
    fun aRefusedLoadEchoIsExplained() {
        assertEquals("Chamber too warm. Open the door or run the fans until it's under 45 °C.", FilamentEcho.problem("ams_change_filament", -2, 45))
        assertNull(FilamentEcho.problem("ams_change_filament", 0, null))
        assertNull(FilamentEcho.problem("ams_change_filament", null, null))
    }
}
