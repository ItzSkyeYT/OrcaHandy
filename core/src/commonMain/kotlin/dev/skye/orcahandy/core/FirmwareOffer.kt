package dev.skye.orcahandy.core

/**
 * Issue #32: what the printer says about a waiting firmware update (`upgrade_state`, as Bambu Studio
 * reads it in DeviceCore/DevUpgrade.cpp). Updating stays in Bambu Handy or on the printer's screen.
 */
object FirmwareOffer {
    private val VERSION = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){1,4}")

    /** A version number the printer sent, if it looks like one ("01.03.00.00"); anything else is dropped. */
    fun cleanVersion(text: String?): String? = text?.trim()?.takeIf { VERSION.matches(it) }

    /**
     * Bambu's release notes for [model] (the names [dev.skye.orcahandy.core.lan.BambuModels] gives), from
     * bambulab.com's firmware pages (checked 10 Dec 2026); the list of all printers when the model is unknown.
     */
    fun releaseNotesUrl(model: String?): String {
        val slug = when (model?.lowercase()?.removePrefix("bambu lab ")?.trim()) {
            "x1", "x1 carbon", "x1c" -> "x1"
            "x1e" -> "x1e"
            "p1p", "p1s" -> "p1"
            "a1" -> "a1"
            "a1 mini" -> "a1-mini"
            "h2d" -> "h2d"
            "h2d pro" -> "h2d-pro"
            "h2s" -> "h2s"
            "h2c" -> "h2c"
            "p2s" -> "p2s"
            "x2d" -> "x2d"
            "a2l" -> "a2l"
            "h3c" -> "h3c"
            else -> "all"
        }
        return "https://bambulab.com/en/support/firmware-download/$slug"
    }
}
