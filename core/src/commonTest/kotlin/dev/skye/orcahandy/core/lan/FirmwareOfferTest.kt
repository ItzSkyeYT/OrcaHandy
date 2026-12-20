package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.FirmwareOffer
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FirmwareOfferTest {
    private fun read(json: String) = BambuReport.read(StrictJsonParser.parse(json, 16) as JsonValue.Obj)

    @Test
    fun aWaitingUpdateIsReadWithItsVersion() {
        val offer = read("""{"gcode_state":"IDLE","upgrade_state":{"new_version_state":1,"ota_new_version_number":"01.03.00.00"}}""")
        assertEquals(true, offer.firmwareUpdate)
        assertEquals("01.03.00.00", offer.firmwareNewVersion)
        val fromList = read("""{"upgrade_state":{"new_version_state":1,"new_ver_list":[{"name":"ams","new_ver":"00.00.07.00"},{"name":"ota","new_ver":"01.04.00.00"}]}}""")
        assertEquals("01.04.00.00", fromList.firmwareNewVersion)
        assertEquals(false, read("""{"upgrade_state":{"new_version_state":2}}""").firmwareUpdate)
        assertNull(read("""{"gcode_state":"IDLE"}""").firmwareUpdate, "nothing said: unknown")
        assertNull(read("""{"upgrade_state":{"new_version_state":1,"ota_new_version_number":"<b>hi</b>"}}""").firmwareNewVersion, "not a version")
    }

    @Test
    fun releaseNotesGoToTheModelsPage() {
        assertEquals("https://bambulab.com/en/support/firmware-download/p2s", FirmwareOffer.releaseNotesUrl("P2S"))
        assertEquals("https://bambulab.com/en/support/firmware-download/a1-mini", FirmwareOffer.releaseNotesUrl("A1 mini"))
        assertEquals("https://bambulab.com/en/support/firmware-download/x1", FirmwareOffer.releaseNotesUrl("X1 Carbon"))
        assertEquals("https://bambulab.com/en/support/firmware-download/all", FirmwareOffer.releaseNotesUrl(null))
    }
}
