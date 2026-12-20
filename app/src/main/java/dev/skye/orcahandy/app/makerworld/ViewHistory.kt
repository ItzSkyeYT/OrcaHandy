package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The models you opened in the MakerWorld tab, newest first.
 * Only on this phone, never sent; apart from what For you learns, so clearing one leaves the other.
 */
class ViewHistory(private val file: File) {
    private val _cards = MutableStateFlow(runCatching { file.takeIf { it.isFile }?.readText()?.let(CardJson::read) }.getOrNull().orEmpty())
    val cards: StateFlow<List<MwCard>> = _cards

    fun add(card: MwCard) {
        _cards.value = (listOf(card) + _cards.value.filter { it.id != card.id }).take(MAX)
        keep()
    }

    fun clear() {
        _cards.value = emptyList()
        writer.execute { file.delete() }
    }

    // Written on a thread of its own, in order: the model page adds to it on the main thread.
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "orca-history").apply { isDaemon = true } }

    private fun keep() {
        val cards = _cards.value
        writer.execute { write(cards) }
    }

    private fun write(cards: List<MwCard>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(CardJson.write(cards))
            tmp.renameTo(file)
        }.logFailure("OrcaMakerWorld", "keeping the viewing history")
    }

    private companion object { const val MAX = 300 }
}
