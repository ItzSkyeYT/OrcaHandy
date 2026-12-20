package dev.skye.orcahandy.camcore

import java.io.File
import java.net.URLDecoder

/**
 * OrcaHandy's side of [CamTimelapse], one set of answers for both ways in: HTTP at home ([CamHttpServer]) and the remote
 * link's data channel away ([dev.skye.orcahandy.camcore.remote.RemoteControl]'s "get"), so it reaches OrcaHandy
 * without being on the same network.
 */
object CamTimelapseRoutes {
    sealed class Answer {
        /** A short answer in words, with its HTTP status. */
        data class Text(val code: Int, val words: String) : Answer()
        /** The jobs and their videos ([CamTimelapseStore.statusJson]). */
        data class Json(val text: String) : Answer()
        /** A made video. */
        data class Video(val file: File) : Answer()
    }

    /** True for the addresses answered here. */
    fun handles(path: String): Boolean = path.startsWith("/timelapse/")

    fun answer(path: String, param: (String) -> String?, store: CamTimelapse): Answer {
        if (path == "/timelapse/status") return Answer.Json(CamTimelapseStore.statusJson(store.status()))
        val job = param("job")
        if (job == null || !CamTimelapseIds.valid(job)) return Answer.Text(400, "Which print? job=letters, digits, - or _")
        return when (path) {
            // "OK 12": how many pictures the print has now, so OrcaHandy can show it.
            // One picture with each timelapse lens (the normal one and the widest, when the Cam has both).
            "/timelapse/frame" -> if (store.frames(job)) {
                Answer.Text(200, "OK " + (store.status().firstOrNull { it.id == job }?.pictures ?: 0))
            } else {
                Answer.Text(409, "No picture taken.")
            }
            "/timelapse/finish" -> if (store.finish(job)) Answer.Text(200, "OK") else Answer.Text(404, "No such timelapse.")
            "/timelapse/delete" -> if (store.delete(job)) Answer.Text(200, "OK") else Answer.Text(500, "Not deleted.")
            // lens=ID: that lens's video, as /timelapse/status lists them; none: the main one.
            "/timelapse/video" -> store.video(job, param("lens")?.takeIf { it.isNotEmpty() })?.let { Answer.Video(it) }
                ?: Answer.Text(404, "No video yet.")
            else -> Answer.Text(404, "Not here.")
        }
    }

    /** "job=a&lens=b" as name to value, decoded; the last of a name wins. */
    fun query(text: String): Map<String, String> = text.split('&').filter { it.isNotEmpty() }.associate { pair ->
        val name = pair.substringBefore('=')
        val value = pair.substringAfter('=', "")
        decode(name) to decode(value)
    }

    private fun decode(text: String): String = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

    fun statusLine(code: Int): String = when (code) {
        200 -> "200 OK"
        400 -> "400 Bad Request"
        404 -> "404 Not Found"
        409 -> "409 Conflict"
        else -> "500 Internal Server Error"
    }
}
