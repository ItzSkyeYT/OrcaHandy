package dev.skye.orcahandy.core

/** How bad a printer's alert is, as Bambu ranks its health messages (HMS). */
enum class AlertLevel { FATAL, SERIOUS, COMMON, INFO, UNKNOWN }

/**
 * One of the printer's own health messages (Bambu's HMS; issue #25): its code as Bambu's apps and wiki
 * write it ("0C00_0300_0002_0001") and how bad it is. Bambu's explanation is one tap away ([helpUrl]);
 * the app keeps no copy of Bambu's texts.
 */
data class PrinterAlert(val code: String, val level: AlertLevel) {
    init {
        require(CODE.matches(code)) { "an HMS code is four groups of four hex digits" }
    }

    /** The part of the printer it is about, in words, when the code's first byte is one Bambu Studio names. */
    val part: String? get() = when (code.take(2)) {
        "03" -> "Motion"
        "05" -> "Mainboard"
        "07" -> "AMS"
        "08" -> "Toolhead"
        "0C" -> "Camera and AI checks"
        else -> null
    }

    /** Bambu's own page for this code: its redirect picks the wiki page (unknown codes land on the HMS home). */
    val helpUrl: String get() = "https://e.bambulab.com/index.php?e=${code.replace("_", "")}&s=device_hms&lang=en"

    companion object {
        val CODE = Regex("[0-9A-F]{4}(_[0-9A-F]{4}){3}")

        /**
         * Where [helpUrl]'s redirect sends a code the wiki has no page for: its HMS home, which helps nobody.
         * Adding the printer (`d=`, as Bambu Studio does) sends even more codes there for a P2S, so the link
         * stays without it.
         */
        const val HMS_HOME = "https://wiki.bambulab.com/en/hms/home"

        private val HOME = Regex("^https?://wiki\\.bambulab\\.com/[a-z-]+/hms/home/?(\\?.*)?$")

        /** Whether a redirect's [location] is [HMS_HOME] (any language), not a page about the code. */
        fun isHmsHome(location: String?): Boolean = location != null && HOME.matches(location.trim())
    }
}

/**
 * The alerts worth a notification in [current] (fatal or serious ones) that weren't already in
 * [notified]: what the printer raised since. Issue #25. The caller keeps [notified] per printer.
 */
fun alertsToNotify(notified: Set<String>, current: List<PrinterAlert>): List<PrinterAlert> =
    current.filter { (it.level == AlertLevel.FATAL || it.level == AlertLevel.SERIOUS) && it.code !in notified }
