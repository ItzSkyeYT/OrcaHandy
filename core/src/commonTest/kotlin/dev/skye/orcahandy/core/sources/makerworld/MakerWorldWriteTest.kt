package dev.skye.orcahandy.core.sources.makerworld

import kotlin.test.Test
import kotlin.test.assertEquals

/** What a comment sends for the people picked from the @ list. */
class MakerWorldWriteTest {
    private fun pick(text: String, picked: List<MakerWorldWrite.Picked>, name: String, handle: String): Pair<String, List<MakerWorldWrite.Picked>> {
        val shown = MakerWorldWrite.shownAs(picked, name, handle)
        val at = text.lastIndexOf('@')
        val (t, _) = MakerWorldWrite.withMention(text, at, text.length, shown)
        return t to picked.filter { it.handle != handle } + MakerWorldWrite.Picked(shown, handle)
    }

    @Test
    fun aPickedNameIsSentAsTheHandle() {
        val (text, picked) = pick("thanks @Al", emptyList(), "Alex", "alex123")
        assertEquals("thanks @Alex ", text)
        assertEquals("thanks @alex123", MakerWorldWrite.words(text, picked).content)
        assertEquals("thanks @Alex", MakerWorldWrite.words(text, picked).message)
    }

    @Test
    fun twoPeopleWithOneNameEachGetTheirOwnHandle() {
        var (text, picked) = pick("@Al", emptyList(), "Alex", "alex123")
        val second = pick("${text}and @Al", picked, "Alex", "alexprints")
        text = second.first; picked = second.second
        // The second one goes in as its handle, so the two stay apart when it's sent.
        assertEquals("@Alex and @alexprints ", text)
        assertEquals("@alex123 and @alexprints", MakerWorldWrite.words(text, picked).content)
    }

    @Test
    fun theSamePersonTwiceStaysTheirName() {
        var (text, picked) = pick("@Al", emptyList(), "Alex", "alex123")
        val again = pick("${text}and @Al", picked, "Alex", "alex123")
        text = again.first; picked = again.second
        assertEquals("@Alex and @Alex ", text)
        assertEquals("@alex123 and @alex123", MakerWorldWrite.words(text, picked).content)
    }
}
