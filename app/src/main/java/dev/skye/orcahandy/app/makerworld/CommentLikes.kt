package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import java.io.File

/**
 * The comments, ratings and replies you liked from this phone (by [dev.skye.orcahandy.core.sources.makerworld.MwThreads.key]):
 * comments are read signed out, so MakerWorld never says which ones you liked, and the heart would show empty again next
 * time. One key a line, the newest last, [MAX] at most.
 */
class CommentLikes(private val file: File) {
    private val keys = LinkedHashSet<String>()

    init {
        runCatching { file.takeIf { it.isFile }?.readLines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.let { keys.addAll(it) } }.logFailure("OrcaMakerWorld", "reading the comment likes")
    }

    @Synchronized fun all(): Set<String> = keys.toSet()

    @Synchronized fun isLiked(key: String): Boolean = key in keys

    /** Liked ([liked]) or not any more; kept on the phone at once. */
    @Synchronized fun set(key: String, liked: Boolean) {
        val changed = if (liked) { keys.remove(key); keys.add(key) } else keys.remove(key)
        if (!changed && !liked) return
        while (keys.size > MAX) keys.remove(keys.first())
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(keys.joinToString("\n"))
            tmp.renameTo(file)
        }.logFailure("OrcaMakerWorld", "keeping the comment likes")
    }

    companion object { const val MAX = 3000 }
}
