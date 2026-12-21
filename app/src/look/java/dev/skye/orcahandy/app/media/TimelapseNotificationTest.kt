package dev.skye.orcahandy.app.media

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** One notification when a print ends: its timelapses join "Print finished" while it's still showing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TimelapseNotificationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Before
    fun allowed() {
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun group(vararg labels: String) = TimelapseChoices.Group(
        id = "g1", printerId = "p2s-1", printerName = "Workshop P2S", jobName = "Clip.3mf", printKey = "k",
        createdAt = System.currentTimeMillis(), videos = labels.map { TimelapseChoices.Video("content://v/$it", it) }, attached = null,
    )

    private fun printFinished() {
        manager.createNotificationChannel(NotificationChannel("print_updates", "Prints", NotificationManager.IMPORTANCE_DEFAULT))
        val text = "Clip.3mf is done on Workshop P2S."
        manager.notify(
            "p2s-1".hashCode(),
            Notification.Builder(context, "print_updates").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Print finished").setContentText(text)
                .setWhen(System.currentTimeMillis()) // the test system's own clock starts at zero
                .addExtras(Bundle().apply { putString(TimelapseChoices.EXTRA_FINISHED_TEXT, text) }).build(),
        )
    }

    private fun title(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun text(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    @Test
    fun theTimelapsesJoinPrintFinishedAndCountUpInPlace() {
        printFinished()
        TimelapseChoices.notifyReady(context, group("Side cam 1x"))
        val first = manager.activeNotifications.single().notification
        assertEquals("Clip.3mf is done on Workshop P2S. Its timelapse is ready.", text(first))
        assertEquals(listOf("Watch the timelapse"), first.actions.map { it.title.toString() })
        TimelapseChoices.notifyReady(context, group("Side cam 1x", "Side cam wide", "Printer camera"))
        val all = manager.activeNotifications.single()
        assertEquals("p2s-1".hashCode(), all.id)
        assertEquals("Print finished", title(all.notification))
        assertEquals("Clip.3mf is done on Workshop P2S. 3 timelapses ready: pick one.", text(all.notification))
        assertEquals(listOf("Pick a timelapse"), all.notification.actions.map { it.title.toString() })
    }

    @Test
    fun withPrintFinishedGoneTheyComeOnTheirOwn() {
        TimelapseChoices.notifyReady(context, group("Side cam 1x", "Printer camera"))
        val alone = manager.activeNotifications.single()
        assertEquals("2 timelapses ready", title(alone.notification))
    }
}
