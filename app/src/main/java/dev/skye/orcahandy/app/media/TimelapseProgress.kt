package dev.skye.orcahandy.app.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The timelapse each printer's print is getting now, for its page ("Timelapse: 42 pictures on the Cam"):
 * set by [TimelapseRecorder] as pictures are taken, gone when the print ends. A Cam timelapse can be seen
 * working during the print instead of finding out at the end.
 */
object TimelapseProgress {
    data class Count(val pictures: Int, val onCam: Boolean)

    private val counts = MutableStateFlow<Map<String, Count>>(emptyMap())
    val pictures: StateFlow<Map<String, Count>> = counts.asStateFlow()

    internal fun set(printerId: String, count: Count) = counts.update { it + (printerId to count) }

    internal fun clear(printerId: String) = counts.update { it - printerId }

    /** "Timelapse 42" or "Timelapse 42 on the Cam". */
    fun words(count: Count): String = "Timelapse ${count.pictures}" + if (count.onCam) " on the Cam" else ""

    /**
     * A printer's print whose timelapses wait to be picked from (one from each camera, the user keeps one): the
     * latest such print ([groupId], [videos] versions) and how many prints wait.
     */
    data class Choice(val groupId: String, val jobName: String?, val videos: Int, val prints: Int)

    private val waiting = MutableStateFlow<Map<String, Choice>>(emptyMap())

    /** By printer id; shown on the printer's page until picked. */
    val choices: StateFlow<Map<String, Choice>> = waiting.asStateFlow()

    internal fun setChoices(choices: Map<String, Choice>) {
        waiting.value = choices
    }

    /** The printer page's card was tapped: the app opens the page to pick (a group id), once. */
    val openChoice = MutableStateFlow<String?>(null)

    /** "2 timelapses of 3DBenchy to pick from" for the printer's page. */
    fun choiceWords(choice: Choice): String =
        "${choice.videos} timelapses of ${choice.jobName ?: "the last print"} to pick from" +
            if (choice.prints > 1) " (and ${choice.prints - 1} more print${if (choice.prints > 2) "s" else ""})" else ""
}

/** The picture count in the Cam's answer to a picture ("OK 12"), or null from an older Cam ("OK"). */
internal fun camPictureCount(answer: String): Int? = answer.trim().removePrefix("OK").trim().toIntOrNull()
