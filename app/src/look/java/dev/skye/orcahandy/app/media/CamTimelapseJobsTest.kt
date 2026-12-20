package dev.skye.orcahandy.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CamTimelapseJobsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val jobs = CamTimelapseJobs(context)

    private fun job(cam: String, key: String = "pw7k-0", name: String = "top") =
        CamTimelapseJobs.Job(key, "p2s", cam, "Workshop P2S", name, over = false)

    @Test
    fun twoCamsOnOnePrinterKeepTheirOwnRecordUnderTheSameId() {
        // A Cam watching the printer names every print "-0": the second Cam's end must not take the first one's place.
        jobs.markOver(job("side1"))
        jobs.markOver(job("side2"))
        assertEquals(listOf("side1"), jobs.waiting("side1").map { it.camId })
        assertEquals(listOf("side2"), jobs.waiting("side2").map { it.camId })
        jobs.forget(jobs.waiting("side1").single())
        assertTrue(jobs.waiting("side1").isEmpty())
        assertEquals(1, jobs.waiting("side2").size)
    }

    @Test
    fun aRecordKeptByIdAloneBefore17DecIsStillFetchedAndForgotten() {
        val old = job("side1").copy(over = true)
        context.getSharedPreferences("cam_timelapses", android.content.Context.MODE_PRIVATE).edit()
            .putString("over:" + old.key, old.encode()).commit()
        assertEquals(listOf(old), jobs.waiting("side1"))
        jobs.forget(old)
        assertTrue(jobs.waiting().isEmpty())
    }

    @Test
    fun videosFoundOnTheCamAreKeptWithoutTouchingThePrintUnderWay() {
        // A print OrcaHandy sees now, on the same Cam, while the Cam has videos of prints it never saw.
        jobs.setRunning(job("side1", name = "benchy"))
        jobs.noteFound(job("side1").copy(over = true))
        assertEquals("benchy", jobs.running("p2s", "side1")?.jobName)
        val found = jobs.waiting("side1").single()
        assertEquals(null, found.jobName)
        assertEquals(null, found.startedAt)
    }

    @Test
    fun aVideoSavedButNotDeletedIsMarkedUntilTheCamsCopyGoes() {
        jobs.markSaved("side1", "pw7k-0_abc", null)
        jobs.markSaved("side1", "pw7k-0_abc", "wide")
        assertTrue(jobs.savedHere("side1", "pw7k-0_abc", null))
        assertTrue(jobs.savedHere("side1", "pw7k-0_abc", "wide"))
        assertTrue(!jobs.savedHere("side1", "pw7k-0_def", null))
        jobs.forgetSaved("side1", "pw7k-0_abc")
        assertTrue(!jobs.savedHere("side1", "pw7k-0_abc", null))
        assertTrue(!jobs.savedHere("side1", "pw7k-0_abc", "wide"))
    }

    @Test
    fun aFoundRecordNeverReplacesAPrintsOwnAndForgettingOneSparesAnother() {
        jobs.markOver(job("side1", name = "benchy"))
        assertTrue(!jobs.noteFound(job("side1").copy(over = true)))
        assertEquals("benchy", jobs.waiting("side1").single().jobName)
        // Fetched as "benchy", but a newer print's record took the same id meanwhile: that one stays.
        val fetched = jobs.waiting("side1").single()
        jobs.markOver(job("side1", name = "cube"))
        jobs.forget(fetched)
        assertEquals("cube", jobs.waiting("side1").single().jobName)
    }
}
