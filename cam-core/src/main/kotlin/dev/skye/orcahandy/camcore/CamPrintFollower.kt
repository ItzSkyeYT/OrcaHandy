package dev.skye.orcahandy.camcore

/**
 * What the Cam does with each report of a print it watches itself (16 Dec): when its timelapse begins, when a picture is
 * taken (each new layer), and when another print takes over the same id. No Android in here, so it's tested.
 *
 * Without a start time every print has one id ("-0"), so a print is new too when, under a job seen printing (layers
 * rising twice), its name changes or its percentage goes back (the end of the last one was missed). Not before: a
 * print's first reports still carry the last print's layer and name ("Impossible Shape" began at layer
 * ~200 and was split four seconds in when that fell to 0). And not by the layer alone: printing one object at a time,
 * each object starts again from layer 1 (the phone's own rule, TimelapsePrints.startedOver, goes by the percentage too).
 */
class CamPrintFollower {
    private companion object {
        /** Percents the reported progress can step back without meaning another print. */
        const val SLACK_PERCENT = 2
    }

    /** The print's timelapse being taken, or null. */
    var job: String? = null
        private set
    private var lastLayer: Int? = null
    private var lastName: String? = null
    private var lastPercent: Int? = null
    private var risen = 0

    /**
     * A report while printing, under [key]. [begin] starts the timelapse ([CamTimelapse.begin]) and says whether it could
     * (false: the last video is still being made; the next report tries again). Returns false while waiting for that.
     */
    fun printing(
        key: String,
        name: String?,
        layer: Int?,
        percent: Int?,
        startKnown: Boolean,
        begin: (newPrint: Boolean) -> Boolean,
        rename: (String) -> Unit,
        picture: () -> Unit,
    ): Boolean {
        val previous = lastLayer
        val before = lastPercent
        val nameChanged = name != null && lastName != null && name != lastName
        // Behind where it was by its percentage; at the very start (a print stopped in its first percents) by percent and
        // layer together, as the phone's TimelapsePrints.startedOver.
        val wentBack = percent != null && before != null && (
            percent < before - SLACK_PERCENT ||
                // Back to nothing once it had begun: a running print's percentage never goes back to 0, even from 1 or 2
                // (a print stopped in its first percents, its end missed).
                (percent == 0 && before > 0) ||
                (percent <= 1 && percent <= before && layer != null && previous != null && layer <= 1 && previous > 2)
            )
        val restarted = job == key && !startKnown && risen >= 2 && (nameChanged || wentBack)
        if (job != key || restarted) {
            if (!begin(restarted)) return false
            job = key
            lastLayer = null
            lastName = name
            lastPercent = null
            risen = 0
        } else if (nameChanged) {
            // The start's stale name put right on the folder (it tells prints sharing an id apart).
            rename(name!!)
        }
        if (name != null) lastName = name
        if (percent != null) lastPercent = percent
        val last = lastLayer
        // A stale layer from the last print, then this one's own: followed down without a picture.
        if (last != null && layer != null && layer < last && risen < 2) lastLayer = layer
        val now = lastLayer
        // A picture for each new layer; once printing, for any change of layer (one object at a time goes back to 1).
        if (now == null || (layer != null && (layer > now || (risen >= 2 && layer != now)))) {
            if (now != null) risen++
            lastLayer = layer ?: 0
            picture()
        }
        return true
    }

    /** The print ended (finished, failed, or the printer idle): the job whose video is to be made now, or null. */
    fun over(): String? {
        val ended = job ?: return null
        job = null
        lastLayer = null
        lastName = null
        lastPercent = null
        risen = 0
        return ended
    }
}
