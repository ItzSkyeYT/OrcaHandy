// iOS version of core's androidMain CameraProbe: the address guess is Android's; checking an http camera (which
// probes several paths) isn't on iOS yet, and says so. (OrcaHandy on iOS.)
package dev.skye.orcahandy.core.camera

object CameraProbe {
    class Result(
        val kind: CameraKind?,
        val address: String,
        val foundElsewhere: Boolean,
        val note: String,
        val needsLogin: Boolean = false,
    ) {
        val foundPath: String?
            get() = if (foundElsewhere) address.substringAfter("://").let { rest -> rest.indexOf('/').let { if (it < 0) "/" else rest.substring(it) } } else null

        override fun toString(): String = "CameraProbe.Result(kind=$kind, foundElsewhere=$foundElsewhere, needsLogin=$needsLogin, address=<redacted>)"
    }

    fun guessFromAddress(text: String): CameraKind? {
        val lower = text.trim().lowercase()
        if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")) return CameraKind.RTSP
        val path = lower.substringBefore('#').substringBefore('?')
        if (path.endsWith(".m3u8")) return CameraKind.HLS
        return null
    }

    fun probe(
        address: String,
        @Suppress("UNUSED_PARAMETER") username: String = "",
        @Suppress("UNUSED_PARAMETER") password: String = "",
        @Suppress("UNUSED_PARAMETER") trustSelfSigned: Boolean = false,
        @Suppress("UNUSED_PARAMETER") isCancelled: () -> Boolean = { false },
    ): Result {
        val typed = address.trim()
        guessFromAddress(typed)?.let { return Result(it, typed, false, "Looks like a ${it.name.lowercase()} camera.") }
        return Result(null, typed, false, "Checking http cameras isn't on iOS yet. Pick its kind by hand.")
    }
}
