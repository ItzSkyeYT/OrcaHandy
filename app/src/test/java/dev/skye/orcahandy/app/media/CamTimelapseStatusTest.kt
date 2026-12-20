package dev.skye.orcahandy.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CamTimelapseStatusTest {
    private val status = """{"jobs":[{"id":"oh1x-a","pictures":12,"state":"taking","bytes":0},""" +
        """{"id":"oh1x-b","pictures":0,"state":"ready","bytes":48213377}]}"""

    @Test
    fun findsEachJob() {
        assertEquals("taking" to 0L, camStatusEntry(status, "oh1x-a"))
        assertEquals("ready" to 48_213_377L, camStatusEntry(status, "oh1x-b"))
        assertNull(camStatusEntry(status, "oh1x"))
        assertNull(camStatusEntry("""{"jobs":[]}""", "oh1x-a"))
    }

    // A Cam watching the printer itself (17 Dec): every print "pw7k-0" (no start time), earlier prints put aside.
    private val own = """{"jobs":[{"id":"pw7k-0","pictures":40,"state":"taking","bytes":0,"name":"Benchy","videos":[]},""" +
        """{"id":"pw7k-0_m1","pictures":0,"state":"ready","bytes":900,"name":"top","videos":[{"lens":null,"label":null,"bytes":900}]},""" +
        """{"id":"pw7k-0_m0","pictures":2,"state":"failed","bytes":0,"name":"say \"hi\" \\ there","videos":[]},""" +
        """{"id":"pw9z-0","pictures":0,"state":"ready","bytes":5,"videos":[]}]}"""

    @Test
    fun readsEveryJobWithItsName() {
        val jobs = camStatusJobs(own)
        assertEquals(listOf("pw7k-0", "pw7k-0_m1", "pw7k-0_m0", "pw9z-0"), jobs.map { it.id })
        assertEquals(listOf("taking", "ready", "failed", "ready"), jobs.map { it.state })
        assertEquals("top", jobs[1].name)
        assertEquals("say \"hi\" \\ there", jobs[2].name)
        assertNull(jobs[3].name) // a Cam from before 17 Dec: no names
    }

    @Test
    fun aPrintTakesItsOwnFinishedVideoNeverOneStillTaking() {
        // "top" ended while away; "Benchy" is printing now under the same id: top's video, put aside, is the one.
        assertEquals("pw7k-0_m1", camOwnJob(own, "pw7k-0", "top"))
        // No name kept or asked: the oldest done (put aside earliest), the failed one here.
        assertEquals("pw7k-0_m0", camOwnJob(own, "pw7k-0", null))
        assertEquals("pw7k-0_m0", camOwnJob(own, "pw7k-0", "a name the Cam doesn't have"))
        // The one still taking is never picked: Benchy's video isn't done.
        val onlyTaking = """{"jobs":[{"id":"pw7k-0","pictures":40,"state":"taking","bytes":0,"name":"Benchy","videos":[]}]}"""
        assertNull(camOwnJob(onlyTaking, "pw7k-0", "Benchy"))
        // Another printer's ids aren't this one's.
        assertEquals("pw9z-0", camOwnJob(own, "pw9z-0", null))
        assertNull(camOwnJob(own, "pw7", null))
        // Done under the print's own id (nothing put aside): that one.
        assertEquals("pw7k-0", camOwnJob("""{"jobs":[{"id":"pw7k-0","pictures":0,"state":"ready","bytes":9}]}""", "pw7k-0", "top"))
    }

    @Test
    fun aPrintsOwnVideoIsTheNewestUnderItsName() {
        // A reprint of "top": two done under that name; the record is the latest print's, so the newest is its own.
        val two = """{"jobs":[{"id":"pw7k-0","pictures":9,"state":"taking","bytes":0,"name":"Benchy","videos":[]},""" +
            """{"id":"pw7k-0_m0","pictures":0,"state":"ready","bytes":5,"name":"top","videos":[]},""" +
            """{"id":"pw7k-0_m1","pictures":0,"state":"ready","bytes":6,"name":"top","videos":[]}]}"""
        assertEquals("pw7k-0_m1", camOwnNamed(two, "pw7k-0", "top"))
        // Its name not there (another print's, or a Cam without names): none is taken for it.
        assertNull(camOwnNamed(two, "pw7k-0", "Gears"))
        assertNull(camOwnNamed(two, "pw7k-0", null))
        // Still taking is never its own video yet.
        assertNull(camOwnNamed(two, "pw7k-0", "Benchy"))
    }
}
