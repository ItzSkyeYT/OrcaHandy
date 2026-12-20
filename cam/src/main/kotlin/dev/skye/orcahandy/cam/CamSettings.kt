package dev.skye.orcahandy.cam

import android.content.Context
import dev.skye.orcahandy.camcore.CAM_HTTP_PORT
import dev.skye.orcahandy.camcore.CAM_RTSP_PORT
import dev.skye.orcahandy.camcore.CamPairing

/** How the owner set the camera up. The service reads it when it starts; the screens change it. */
data class CamSettings(
    /** The name OrcaHandy shows ("Printer cam"). */
    val name: String = "Printer cam",
    /** The pairing password (see CamAccess). Made once, kept until the owner makes a new one. */
    val password: String,
    /** No password on the home network (for OrcaSlicer and the like). Off by default. */
    val openOnHomeNetwork: Boolean = false,
    /** The lens to open ([dev.skye.orcahandy.camcore.CamLens.id]); null: the main back lens. */
    val lens: String? = null,
    /** The encoded picture's height (1080, 720 or 480) and frame rate the camera aims for. */
    val height: Int = 1080,
    val fps: Int = 30,
    /** The encoder's highest bitrate; it goes lower when the phone is hot or the network slow. */
    val maxBitrateKbps: Int = 8_000,
    /** Start the camera after the phone restarts. */
    val startOnBoot: Boolean = true,
    val rtspPort: Int = CAM_RTSP_PORT,
    val httpPort: Int = CAM_HTTP_PORT,
    /** Reachable away from home: through public Nostr relays and WebRTC (on by default, no self-hosting needed). */
    val remote: Boolean = true,
    /**
     * A TURN relay for when a direct link can't be made (strict mobile networks): "turn:host:port",
     * its user and its password. Empty: a public one when a key has been set, otherwise direct only.
     */
    val turnUrl: String = "",
    val turnUser: String = "",
    val turnPassword: String = "",
    /** This Cam, for OrcaHandy to know it again whatever its addresses become (in the pairing code). */
    val id: String = "",
)

/** The settings in the app's private preferences. Main thread or any: SharedPreferences is thread-safe. */
class CamSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cam", Context.MODE_PRIVATE)

    fun load(): CamSettings {
        val password = prefs.getString(KEY_PASSWORD, null) ?: CamPairing.newPassword().also { prefs.edit().putString(KEY_PASSWORD, it).apply() }
        val id = prefs.getString(KEY_ID, null) ?: ("cam-" + CamPairing.newPassword().take(10)).also { prefs.edit().putString(KEY_ID, it).apply() }
        return CamSettings(
            name = prefs.getString("name", null) ?: "Printer cam",
            password = password,
            openOnHomeNetwork = prefs.getBoolean("open", false),
            lens = prefs.getString("lens", null),
            height = prefs.getInt("height", 1080),
            fps = prefs.getInt("fps", 30),
            maxBitrateKbps = prefs.getInt("bitrate", 8_000),
            startOnBoot = prefs.getBoolean("boot", true),
            rtspPort = prefs.getInt("rtsp_port", CAM_RTSP_PORT),
            httpPort = prefs.getInt("http_port", CAM_HTTP_PORT),
            remote = prefs.getBoolean("remote", true),
            turnUrl = prefs.getString("turn_url", null).orEmpty(),
            turnUser = prefs.getString("turn_user", null).orEmpty(),
            turnPassword = prefs.getString("turn_password", null).orEmpty(),
            id = id,
        )
    }

    fun save(settings: CamSettings) {
        prefs.edit()
            .putString("name", settings.name)
            .putString(KEY_PASSWORD, settings.password)
            .putBoolean("open", settings.openOnHomeNetwork)
            .putString("lens", settings.lens)
            .putInt("height", settings.height)
            .putInt("fps", settings.fps)
            .putInt("bitrate", settings.maxBitrateKbps)
            .putBoolean("boot", settings.startOnBoot)
            .putInt("rtsp_port", settings.rtspPort)
            .putInt("http_port", settings.httpPort)
            .putBoolean("remote", settings.remote)
            .putString("turn_url", settings.turnUrl)
            .putString("turn_user", settings.turnUser)
            .putString("turn_password", settings.turnPassword)
            .apply()
    }

    private companion object {
        const val KEY_PASSWORD = "password"
        const val KEY_ID = "cam_id"
    }
}
