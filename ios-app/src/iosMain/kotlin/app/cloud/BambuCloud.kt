// iOS version of BambuCloud.kt: the Bambu account runs Bambu's own network plugin under an emulator on Android,
// which iOS can't do, so here the account is UNAVAILABLE and every call says so. Same types, so the shared
// screens show their "not part of this build" state as an Android build without the emulator does.
// (OrcaHandy on iOS: printer commands through the cloud go through a phone at home.)
package dev.skye.orcahandy.app.cloud

import dev.skye.orcahandy.core.cloud.CloudPrinter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BambuCloud {
    enum class Phase {
        UNAVAILABLE,
        SIGNED_OUT,
        WORKING,
        SIGNING_IN,
        SIGNED_IN,
        FAILED,
    }

    data class Account(
        val phase: Phase,
        val step: String? = null,
        val progress: Float? = null,
        val nickname: String? = null,
        val printerCount: Int = 0,
        val pluginVersion: String? = null,
        val problem: String? = null,
        val avatarFile: String? = null,
        val avatarStamp: Long = 0,
        val pluginNotice: String? = null,
    )

    interface Page {
        fun post(messageJson: String)
    }

    private val state = MutableStateFlow(Account(Phase.UNAVAILABLE, problem = NOT_ON_IOS))
    val account: StateFlow<Account> = state.asStateFlow()

    var cameraAsBambuStudio: Boolean = false

    fun pluginDownloaded(): Boolean = false
    fun signIn() = Unit
    fun cancelSignIn() = Unit
    fun retry() = Unit
    fun signOut() = Unit
    fun attachPage(@Suppress("UNUSED_PARAMETER") page: Page?) = Unit
    fun onPageMessage(@Suppress("UNUSED_PARAMETER") message: String) = Unit
    fun printers(): List<CloudPrinter> = emptyList()
    fun hiddenPrinters(): List<CloudPrinter> = emptyList()
    fun hiddenSerials(): Set<String> = emptySet()
    fun setHidden(@Suppress("UNUSED_PARAMETER") serial: String, @Suppress("UNUSED_PARAMETER") hidden: Boolean) = Unit
    fun cameraUnavailableReason(@Suppress("UNUSED_PARAMETER") serial: String): String = NOT_ON_IOS
    fun deviceCertWords(@Suppress("UNUSED_PARAMETER") serial: String): String? = null
    fun renamePrinter(@Suppress("UNUSED_PARAMETER") serial: String, @Suppress("UNUSED_PARAMETER") name: String, done: (Boolean, String) -> Unit) =
        done(false, NOT_ON_IOS)

    /** Bambu Cloud's print history (the stats and spools ask for it when signed in, never here). */
    fun userTasks(@Suppress("UNUSED_PARAMETER") offset: Int, @Suppress("UNUSED_PARAMETER") limit: Int, done: (String?) -> Unit) = done(null)

    companion object {
        const val NOT_ON_IOS = "The Bambu Lab account needs Bambu's own plugin, which only runs on Android. Printers added by IP address work."
    }
}
