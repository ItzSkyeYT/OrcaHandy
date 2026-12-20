package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import dev.skye.orcahandy.core.camera.CameraConfig
import dev.skye.orcahandy.core.camera.CameraConfigCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The extra cameras, groups and per-printer camera choices, saved as one
 * encrypted record (the same Keystore-sealed way printer access codes are
 * saved), because camera passwords are in it. Backups are off for the app and
 * the key cannot leave this phone.
 */
class CameraStore(context: Context, private val sealer: KeystoreSealer = KeystoreSealer("orcahandy_cameras_v1")) {
    private val prefs = context.applicationContext.getSharedPreferences("orcahandy_cameras", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())

    val config: StateFlow<CameraConfig> = state.asStateFlow()

    @Synchronized
    fun update(change: (CameraConfig) -> CameraConfig) {
        state.update { old ->
            val next = change(old)
            if (next != old) {
                val sealed = sealer.seal(CameraConfigCodec.encode(next).toByteArray(Charsets.UTF_8))
                prefs.edit().putString(KEY, sealed).apply()
                if (next.cameras.size != old.cameras.size) {
                    OrcaLog.i("OrcaCamera", "cameras saved: ${old.cameras.size} -> ${next.cameras.size} of the user's own")
                } else {
                    OrcaLog.d("OrcaCamera", "camera settings saved")
                }
            }
            next
        }
    }

    // A record that cannot be opened (the Keystore was reset) starts empty rather than crashing.
    private fun load(): CameraConfig = runCatching {
        prefs.getString(KEY, null)?.let { CameraConfigCodec.decode(String(sealer.open(it), Charsets.UTF_8)) }
    }.logFailure("OrcaCamera", "reading the saved cameras (starting empty)", OrcaLog.Level.ERROR).getOrNull() ?: CameraConfig()

    private companion object {
        const val KEY = "config"
    }
}
