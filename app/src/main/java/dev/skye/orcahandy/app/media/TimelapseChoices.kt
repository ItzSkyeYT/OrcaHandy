package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.skye.orcahandy.app.R
import dev.skye.orcahandy.app.notificationsAllowed
import dev.skye.orcahandy.app.openPageIntent
import dev.skye.orcahandy.app.ui.OpenRequests
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * One print's timelapses from several cameras, for the user to choose the one to keep: the printer's own camera, each
 * Cam lens and each other camera facing the bed make one each. Every saved one joins its print's group; with two or
 * more, "Timelapse ready" opens a page to pick one ([keep] deletes the others), and the printer's page says how many
 * wait ([TimelapseProgress.choices]). Nothing chosen: all of them stay, in the gallery.
 */
internal object TimelapseChoices {
    data class Video(val uri: String, val label: String)

    data class Group(
        val id: String,
        val printerId: String,
        val printerName: String,
        val jobName: String?,
        /** Which print ([TimelapseFolderRule.key]): the Cam's video, fetched later, finds the printer camera's by it. */
        val printKey: String,
        val createdAt: Long,
        val videos: List<Video>,
        /** The video the print history shows (the first saved); [keep] moves it to the one kept. */
        val attached: String?,
        /**
         * "Keep all" was chosen: the group stays (no longer asking) so a video coming late, the printer's own, joins it
         * instead of starting a group of its own and going onto another print of the history.
         */
        val settled: Boolean = false,
    )

    private val state = MutableStateFlow<List<Group>>(emptyList())
    val groups: StateFlow<List<Group>> = state.asStateFlow()

    @Volatile private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            state.value = read(context)
            loaded = true
            publish()
        }
    }

    fun group(id: String): Group? = state.value.firstOrNull { it.id == id }

    /**
     * A timelapse of a print was saved ([uri], from the camera called [label]): it joins the print's group, the
     * print history gets it if it's the first ([onSaved]), and the notification says what is ready.
     */
    @Synchronized
    fun saved(
        context: Context,
        printKey: String,
        printerId: String,
        printerName: String,
        jobName: String?,
        uri: String,
        label: String,
        onSaved: (printerId: String, uri: String) -> Unit,
    ) {
        load(context)
        val now = System.currentTimeMillis()
        val groups = prune(state.value, now)
        val existing = matching(groups, printerId, printKey, jobName, label, now)
        val group = existing?.copy(videos = existing.videos + Video(uri, label))
            ?: Group(idFor(printerId, printKey, now), printerId, printerName, jobName, printKey, now, listOf(Video(uri, label)), attached = uri)
        if (existing == null) runCatching { onSaved(printerId, uri) }.logFailure("OrcaTimelapse", "telling the print its timelapse is saved")
        OrcaLog.i("OrcaTimelapse", "timelapse saved for a print (${group.videos.size} video(s) in its group" + (if (group.settled) ", all kept already)" else ")"))
        write(context, groups.filter { it.id != group.id } + group)
        if (!group.settled) notifyReady(context, group)
    }

    /**
     * Keeps [uri] and deletes the print's other timelapses (deleted, after a few seconds of Undo, which the
     * page gives before calling this). Returns how many couldn't be deleted. [onAttachedChanged]: the print
     * history showed another one, it now shows [uri].
     */
    @Synchronized
    fun keep(context: Context, media: MediaSaver, groupId: String, uri: String, onAttachedChanged: (old: String, new: String) -> Unit): Int {
        val group = group(groupId) ?: return 0
        val now = System.currentTimeMillis()
        keptOne["${group.printerId}|${group.printKey}"] = now
        group.jobName?.let { keptOne["${group.printerId}|name:$it"] = now }
        // Chosen: the printer's own video, noted for later, isn't wanted any more (it outlived the hour above); by key, and by
        // name, as a Cam's video may have started the group under another key.
        PrinterOwnTimelapse.forget(context, group.printerId, group.printKey)
        PrinterOwnTimelapse.forgetByName(context, group.printerId, group.jobName, group.createdAt)
        var failed = 0
        for (video in group.videos) {
            if (video.uri == uri) continue
            if (!media.delete(Uri.parse(video.uri)) && media.exists(Uri.parse(video.uri))) failed++
        }
        if (group.attached != null && group.attached != uri) runCatching { onAttachedChanged(group.attached, uri) }.logFailure("OrcaTimelapse", "moving a print's timelapse to the one kept")
        write(context, state.value.filter { it.id != groupId })
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        OrcaLog.i("OrcaTimelapse", "timelapse kept, the others deleted ($failed could not be)")
        return failed
    }

    /** Prints whose one timelapse was kept in the last hour (printer and print, when): a video of one coming late isn't saved. */
    private val keptOne = HashMap<String, Long>()

    /**
     * One timelapse of this print was kept lately: the printer's own video, made after the print and fetched a few
     * minutes later, isn't saved then (it would start a new group and sit in the gallery after the choice). Only for the
     * print that was kept, one that ended ([endedAt]) before the choice: a reprint of the same file ending after it is
     * another print, with its own video.
     */
    @Synchronized
    fun keptOneOf(printerId: String, printKey: String, jobName: String?, endedAt: Long): Boolean {
        val now = System.currentTimeMillis()
        fun kept(at: Long?) = at != null && now - at < 60 * 60_000L && endedAt <= at
        return kept(keptOne["$printerId|$printKey"]) || (jobName != null && kept(keptOne["$printerId|name:$jobName"]))
    }

    /** Keeps them all: the print stops asking. */
    @Synchronized
    fun keepAll(context: Context, groupId: String) {
        // "Keep all": the printer's own video, if it comes later, joins the group, which stays without asking.
        write(context, state.value.map { if (it.id == groupId) it.copy(settled = true) else it })
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    /** Drops videos deleted elsewhere (the gallery) from the print's group; a group left with one asks no more. */
    @Synchronized
    fun refresh(context: Context, media: MediaSaver, groupId: String): Group? {
        val group = group(groupId) ?: return null
        val there = group.videos.filter { media.exists(Uri.parse(it.uri)) }
        if (there.size == group.videos.size) return group
        val updated = group.copy(videos = there)
        write(context, state.value.map { if (it.id == groupId) updated else it }.filter { it.videos.isNotEmpty() })
        return updated.takeIf { it.videos.isNotEmpty() }
    }

    // ------------------------------------------------------------------ rules (pure, tested on the JVM)

    /**
     * The group a new video of a print joins: the same print ([printKey]); or, when the two paths saw the print a
     * little differently (a start time one knew and the other not), the printer's latest group of the same name
     * from the last [MATCH_MS] that has no video from this camera yet.
     */
    /**
     * The print's group has a video called [label] already: the printer's own, fetched straight from it at home or brought
     * by a Cam that copied it. The other path's copy isn't fetched again.
     */
    fun has(context: Context, printerId: String, printKey: String, jobName: String?, label: String): Boolean {
        load(context)
        return holding(prune(state.value, System.currentTimeMillis()), printerId, printKey, jobName, label, System.currentTimeMillis())
    }

    /**
     * [has], on [groups]: the print's group holding [label]. By name only when one side doesn't know its print's start
     * (what the name match is for): two known starts that differ are two prints.
     */
    internal fun holding(groups: List<Group>, printerId: String, printKey: String, jobName: String?, label: String, now: Long): Boolean =
        groups.any { g ->
            g.printerId == printerId && g.videos.any { it.label == label } &&
                (g.printKey == printKey || (jobName != null && g.jobName == jobName && oneStartUnknown(printKey, g.printKey) && now - g.createdAt in 0..MATCH_MS))
        }

    /** One of two prints' keys has no start: they can't be told apart by it. */
    private fun oneStartUnknown(a: String, b: String): Boolean = startOf(a) == null || startOf(b) == null

    /** When the print of [printKey] began ([TimelapseFolderRule.key]'s first part), if known. */
    private fun startOf(printKey: String): Long? = printKey.substringBefore('|', "").toLongOrNull()

    internal fun matching(groups: List<Group>, printerId: String, printKey: String, jobName: String?, label: String, now: Long): Group? =
        groups.firstOrNull { it.printerId == printerId && it.printKey == printKey && it.videos.none { v -> v.label == label } }
            ?: groups.filter {
                // Not a group made before this print began (an earlier print of the same file).
                it.printerId == printerId && it.jobName == jobName && now - it.createdAt in 0..MATCH_MS && it.videos.none { v -> v.label == label } &&
                    oneStartUnknown(printKey, it.printKey)
            }.maxByOrNull { it.createdAt }

    /**
     * A print with one timelapse waits [SINGLE_KEPT_MS] for another (a Cam's, fetched once home); then it's forgotten. One
     * whose versions were all kept waits [SETTLED_KEPT_MS], as long as the printer's own video can still come.
     */
    internal fun prune(groups: List<Group>, now: Long): List<Group> =
        groups.filter { if (it.settled) now - it.createdAt < SETTLED_KEPT_MS else it.videos.size >= 2 || now - it.createdAt < SINGLE_KEPT_MS }

    /**
     * The prints still asking which timelapse to keep: two or more of them, and not all kept. The printer page and Files
     * both ask through this (Files once went on asking after "Keep all" settled the group: it only counted videos).
     */
    internal fun asking(groups: List<Group>): List<Group> = groups.filter { it.videos.size >= 2 && !it.settled }

    /** The printer page's card: each printer's latest print with timelapses to pick from. */
    internal fun waiting(groups: List<Group>): Map<String, TimelapseProgress.Choice> =
        asking(groups).groupBy { it.printerId }.mapValues { (_, mine) ->
            mine.maxBy { it.createdAt }.let { TimelapseProgress.Choice(it.id, it.jobName, it.videos.size, mine.size) }
        }

    private fun idFor(printerId: String, printKey: String, now: Long) =
        "tl" + (printerId + "|" + printKey).hashCode().toUInt().toString(36) + now.toString(36)

    // ------------------------------------------------------------------ storage and notification

    private fun write(context: Context, groups: List<Group>) {
        state.value = groups
        val json = JSONArray()
        groups.forEach { g ->
            json.put(
                JSONObject()
                    .put("id", g.id).put("printer", g.printerId).put("printerName", g.printerName).put("job", g.jobName ?: JSONObject.NULL)
                    .put("key", g.printKey).put("at", g.createdAt).put("attached", g.attached ?: JSONObject.NULL).put("settled", g.settled)
                    .put("videos", JSONArray().apply { g.videos.forEach { v -> put(JSONObject().put("uri", v.uri).put("label", v.label)) } }),
            )
        }
        prefs(context).edit().putString(KEY, json.toString()).apply()
        publish()
    }

    private fun read(context: Context): List<Group> = runCatching {
        val json = JSONArray(prefs(context).getString(KEY, "[]"))
        (0 until json.length()).mapNotNull { i ->
            val g = json.optJSONObject(i) ?: return@mapNotNull null
            val videos = g.optJSONArray("videos") ?: return@mapNotNull null
            Group(
                id = g.getString("id"),
                printerId = g.getString("printer"),
                printerName = g.optString("printerName", "Printer"),
                jobName = g.optString("job").takeIf { !g.isNull("job") && it.isNotEmpty() },
                printKey = g.optString("key"),
                createdAt = g.optLong("at"),
                videos = (0 until videos.length()).mapNotNull { j -> videos.optJSONObject(j)?.let { Video(it.getString("uri"), it.optString("label", "Timelapse")) } },
                attached = g.optString("attached").takeIf { !g.isNull("attached") && it.isNotEmpty() },
                settled = g.optBoolean("settled", false),
            )
        }
    }.logFailure("OrcaTimelapse", "reading the timelapses waiting for a choice").getOrDefault(emptyList())

    private fun publish() = TimelapseProgress.setChoices(waiting(state.value))

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("timelapse_choices", Context.MODE_PRIVATE)

    @SuppressLint("MissingPermission") // checked by notificationsAllowed()
    internal fun notifyReady(context: Context, group: Group) {
        if (!notificationsAllowed(context)) return
        if (joinFinished(context, group)) return
        val channel = NotificationChannel(CHANNEL_ID, "Timelapses", NotificationManager.IMPORTANCE_LOW).apply {
            description = "A print's timelapse is ready"
        }
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        val print = group.jobName ?: "The print"
        val several = group.videos.size >= 2
        val text = if (several) {
            "$print on ${group.printerName}: ${group.videos.size} versions (${group.videos.joinToString { it.label }}). Pick one."
        } else {
            "$print on ${group.printerName}, from the ${group.videos.single().label.lowercase()}. It's with your snapshots."
        }
        // Its tap plays it in OrcaHandy, or with several, opens the page to pick one.
        val intent = if (several) openPageIntent(context, OpenRequests.TIMELAPSE_CHOICE, group.id) else openPageIntent(context, OpenRequests.TIMELAPSE, group.videos.single().uri)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(if (several) "${group.videos.size} timelapses ready" else "Timelapse ready")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    /**
     * While the print's own "Print finished" is still showing, the timelapses join it (its text and one button, updated
     * in place without a second alert) instead of a notification of their own. False when it isn't showing.
     */
    @SuppressLint("MissingPermission") // checked by notifyReady
    private fun joinFinished(context: Context, group: Group): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val id = group.printerId.hashCode()
        val shown = manager.activeNotifications.firstOrNull { it.id == id && it.tag == null } ?: return false
        val base = shown.notification.extras?.getString(EXTRA_FINISHED_TEXT) ?: return false
        // When it was first made: joining it again and again doesn't make it any newer.
        if (System.currentTimeMillis() - shown.notification.`when` > JOIN_WITHIN_MS) return false
        val several = group.videos.size >= 2
        val line = if (several) "${group.videos.size} timelapses ready: pick one." else "Its timelapse is ready."
        val intent = if (several) openPageIntent(context, OpenRequests.TIMELAPSE_CHOICE, group.id) else openPageIntent(context, OpenRequests.TIMELAPSE, group.videos.single().uri)
        val button = android.app.Notification.Action.Builder(
            null as android.graphics.drawable.Icon?, if (several) PICK else WATCH,
            PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        ).build()
        val others = shown.notification.actions.orEmpty().filter { it.title?.toString() !in setOf(PICK, WATCH) }
        val text = "$base $line"
        val updated = android.app.Notification.Builder.recoverBuilder(context, shown.notification)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setActions(*(listOf(button) + others).toTypedArray())
            .build()
        manager.notify(id, updated)
        manager.cancel(NOTIFICATION_ID)
        dev.skye.orcahandy.core.log.OrcaLog.i("OrcaTimelapse", "notification: \"Print finished\" now says \"$line\"")
        return true
    }

    private const val KEY = "groups"
    private const val PICK = "Pick a timelapse"
    private const val WATCH = "Watch the timelapse"

    /** "Print finished" carries its own text here, so a timelapse can be added to it and counted up. */
    internal const val EXTRA_FINISHED_TEXT = "orcahandy.finished.text"

    /** After this long, "Print finished" belongs to an earlier print. */
    private const val JOIN_WITHIN_MS = 6 * 60 * 60 * 1000L
    private const val CHANNEL_ID = "timelapses"
    private const val NOTIFICATION_ID = 7_101

    /** The printer camera's video and a Cam's of the same print are saved within this long of each other. */
    internal const val MATCH_MS = 12 * 60 * 60 * 1000L

    /** As long as a Cam keeps a video nobody fetched (a week). */
    internal const val SINGLE_KEPT_MS = 7 * 24 * 60 * 60 * 1000L

    /** "Keep all" chosen: the group is kept as long as the printer's own video may still be fetched (3 days, noted). */
    private const val SETTLED_KEPT_MS = 3 * 24 * 60 * 60 * 1000L
}
