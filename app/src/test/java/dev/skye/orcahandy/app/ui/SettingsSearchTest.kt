package dev.skye.orcahandy.app.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private fun titles(query: String, entries: List<SettingEntry> = SETTINGS_INDEX) = searchSettings(query, entries).map { it.title }

    @Test
    fun wordsPeopleUseFindTheSetting() {
        assertTrue(titles("dark").contains("Theme"))
        assertTrue(titles("logout").contains("Sign out"))
        assertTrue(titles("wifi").contains("Start the live view"))
        assertTrue(titles("gallery").contains("Save to"))
        assertTrue(titles("startup").contains("Open on"))
        assertTrue(titles("oled").contains("Pure black"))
        assertTrue(titles("backup").contains("Back up your settings"))
        assertTrue(titles("restore").contains("Back up your settings"))
        assertTrue(titles("new phone").contains("Back up your settings"))
    }

    @Test
    fun theBestMatchComesFirst() {
        assertEquals("Bambu Lab account", titles("sign in").first())
        assertEquals("Sign out", titles("sign out").first())
        assertEquals("Theme", titles("theme").first())
    }

    @Test
    fun slipsAccentsAndCaseAreForgiven() {
        assertTrue(titles("notifcations").contains("Notifications"))
        assertTrue(titles("NOTIF").contains("Notifications"))
        assertTrue(titles("caméras").contains("Cameras"))
        assertTrue(titles("timelaspe").contains("OrcaHandy timelapse"))
        assertTrue(titles("Wi-Fi").contains("Start the live view"))
    }

    @Test
    fun everyWordHasToMatchAndNonsenseFindsNothing() {
        assertTrue(titles("zzqx").isEmpty())
        assertTrue(titles("theme zzqx").isEmpty())
        assertTrue(titles("   ").isEmpty())
    }

    @Test
    fun printersAreFoundByNameAndOpenTheirSettings() {
        val printer = SettingEntry(null, "printer-p1", "Workshop P2S", OrcaIcons.Printer, "P2S printer settings rename access code", printerId = "p1")
        val found = searchSettings("workshop", SETTINGS_INDEX + printer)
        assertEquals("p1", found.first().printerId)
        assertTrue(searchSettings("access code", SETTINGS_INDEX + printer).any { it.printerId == "p1" })
    }

    @Test
    fun everyIndexedSettingIsARowOnItsPage() {
        assertEquals(SETTINGS_INDEX.size, SETTINGS_INDEX.map { it.key }.toSet().size)
        val screen = File("src/main/java/dev/skye/orcahandy/app/ui/SettingsScreen.kt").readText()
        val accountPage = File("src/main/java/dev/skye/orcahandy/app/ui/AccountScreen.kt").readText()
        SETTINGS_INDEX.forEach { entry ->
            if (entry.accountPage) {
                // On the account's page: its row is there by title.
                assertTrue("the account page has no \"${entry.title}\"", accountPage.contains("\"${entry.title}\""))
            } else {
                assertTrue("no row carries key \"${entry.key}\" (${entry.title})", screen.contains("key = \"${entry.key}\"") || screen.contains("\"${entry.key}\" else"))
            }
        }
    }

    @Test
    fun motionAlertsAndLowSpoolsAreFound() {
        assertTrue(titles("motion alerts").contains("All your cameras"))
        assertTrue(titles("spool running low").contains("Print alerts"))
    }
}
