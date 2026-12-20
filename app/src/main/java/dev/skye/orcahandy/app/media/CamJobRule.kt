package dev.skye.orcahandy.app.media

/**
 * Which Cam timelapse a print's picture goes to (#45), apart from Android so it is tested on the JVM: the one
 * under way for the printer when it is the same print, else a new one (and the old one, whose end OrcaHandy
 * missed, is kept to be fetched).
 */
internal object CamJobRule {
    sealed interface Choice {
        /** The same print: carry on with [job] (updated with what is known now; save it when it changed). */
        data class Same(val job: CamTimelapseJobs.Job, val changed: Boolean) : Choice

        /** A new print: [previous] (if any) is over; start a new job. */
        data class New(val previous: CamTimelapseJobs.Job?) : Choice
    }

    fun choose(running: CamTimelapseJobs.Job?, camId: String, jobName: String?, startedAt: Long?): Choice {
        if (running == null || running.camId != camId) return Choice.New(running)
        // The same file printed again after an end OrcaHandy missed is a new print: its start time differs.
        val samePrint = running.startedAt == null || startedAt == null || running.startedAt == startedAt
        if (!samePrint) return Choice.New(running)
        return when {
            running.jobName == jobName ->
                if (running.startedAt == null && startedAt != null) Choice.Same(running.copy(startedAt = startedAt), changed = true)
                else Choice.Same(running, changed = false)
            // The print's name came a report late: still the same print.
            running.jobName == null -> Choice.Same(running.copy(jobName = jobName, startedAt = running.startedAt ?: startedAt), changed = true)
            else -> Choice.New(running)
        }
    }
}
