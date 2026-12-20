package dev.skye.orcahandy.app.media

/**
 * Whose pictures are in a printer's timelapse folder (OrcaHandy's own timelapse, the phone's pictures), apart
 * from Android so it is tested on the JVM. A timelapse could open with an older print's pictures:
 * a print whose end OrcaHandy missed left them, and the next print's were added on top.
 */
internal object TimelapseFolderRule {
    enum class Action {
        /** The same print (or an empty folder): add the picture. */
        KEEP,

        /** Another print's pictures: made into their own video first, then this print starts afresh. */
        FINISH_OLD,

        /** Pictures of an unknown print (from before the folders were tagged): dropped. */
        CLEAR,
    }

    /** A print's tag: its name and start (the printer's own start time), unknown parts left empty. */
    fun key(jobName: String?, startedAt: Long?): String = "${startedAt ?: ""}|${jobName.orEmpty()}"

    /** The print's name in a tag, or null. */
    fun jobNameOf(key: String?): String? = key?.substringAfter('|', "")?.takeIf { it.isNotEmpty() }

    fun onCapture(marker: String?, frames: Int, key: String): Action = when {
        frames == 0 -> Action.KEEP
        marker == null -> Action.CLEAR
        same(marker, key) -> Action.KEEP
        frames >= 2 -> Action.FINISH_OLD
        else -> Action.CLEAR
    }

    /**
     * The same print, as far as can be told: the same name and the same start, where both are known.
     */
    private fun same(a: String, b: String): Boolean {
        val (startA, nameA) = a.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val (startB, nameB) = b.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        // Either may not be known yet: the name and the start can each come a report later.
        return (nameA.isEmpty() || nameB.isEmpty() || nameA == nameB) && (startA.isEmpty() || startB.isEmpty() || startA == startB)
    }
}
