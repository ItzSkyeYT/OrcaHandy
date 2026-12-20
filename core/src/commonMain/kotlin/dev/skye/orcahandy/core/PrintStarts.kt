package dev.skye.orcahandy.core

/**
 * Told each time a print really starts (after its checks pass): the Android app uses it so OrcaHandy's own For you learns
 * which MakerWorld models you print. Null on iOS for now.
 */
object PrintStarts {
    var listener: ((PrintRequest) -> Unit)? = null
}
