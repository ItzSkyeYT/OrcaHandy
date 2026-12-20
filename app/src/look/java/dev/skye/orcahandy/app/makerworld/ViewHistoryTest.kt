package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwDesigner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** The models you opened, newest first and kept on the phone (ViewHistory): order, cap, re-visit, clear, and reading the file back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewHistoryTest {

    private fun historyFile(): File = File(Files.createTempDirectory("view-history").toFile(), "view.json")

    private fun card(id: Long, title: String = "Model $id") = MwCard(
        id = id, title = title, picture = null, portrait = false, designer = MwDesigner(id * 10, "Bed Slinger", null),
        likes = 1, downloads = 2, prints = 3, collections = 4, boosts = 5,
        nsfw = false, printable = true, staffPick = false, tags = listOf("test"), licence = null,
    )

    /** keep() writes on its own thread, one write per add: poll the file for up to 2 s until it holds [ids] in order. */
    private fun waitForCards(file: File, ids: List<Long>): List<MwCard> {
        val deadline = System.currentTimeMillis() + 2000
        var cards = emptyList<MwCard>()
        while (System.currentTimeMillis() < deadline) {
            cards = runCatching { file.takeIf { it.isFile }?.readText()?.let(CardJson::read) }.getOrNull().orEmpty()
            if (cards.map { it.id } == ids) return cards
            Thread.sleep(20)
        }
        return cards
    }

    @Test
    fun newestFirstAndARevisitMovesToTheFront() {
        val history = ViewHistory(historyFile())
        history.add(card(1)); history.add(card(2)); history.add(card(3))
        assertEquals(listOf(3L, 2L, 1L), history.cards.value.map { it.id })
        history.add(card(2, "Model 2, seen again"))
        assertEquals(listOf(2L, 3L, 1L), history.cards.value.map { it.id })
        assertEquals("Model 2, seen again", history.cards.value[0].title)
    }

    @Test
    fun keepsAtMostThreeHundred() {
        val history = ViewHistory(historyFile())
        repeat(310) { history.add(card(it.toLong())) }
        assertEquals(300, history.cards.value.size)
        assertEquals(309L, history.cards.value.first().id)
        assertEquals(10L, history.cards.value.last().id)
    }

    @Test
    fun clearEmptiesIt() {
        val file = historyFile()
        val history = ViewHistory(file)
        history.add(card(1)); history.add(card(2))
        history.clear()
        assertEquals(emptyList<MwCard>(), history.cards.value)
        val deadline = System.currentTimeMillis() + 2000
        while (file.exists() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse(file.exists())
    }

    @Test
    fun aNewViewHistoryOnTheSameFileReadsBackWhatWasKept() {
        val file = historyFile()
        val history = ViewHistory(file)
        history.add(card(1, "Giraffe")); history.add(card(2, "Hippo")); history.add(card(1, "Giraffe"))
        val kept = waitForCards(file, listOf(1L, 2L))
        assertEquals(listOf(1L, 2L), kept.map { it.id })
        assertEquals("Giraffe", kept[0].title)
        assertEquals(listOf(1L, 2L), ViewHistory(file).cards.value.map { it.id })
    }
}
