package dev.skye.orcahandy.camcore.remote

import java.security.SecureRandom
import dev.skye.orcahandy.camcore.CamHttpServer
import dev.skye.orcahandy.camcore.CamRtspServer
import dev.skye.orcahandy.camcore.CamTimelapseIds
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Where a Cam and the phones paired with it meet on Nostr, and the lock on what they say there,
 * both from the pairing secret (the password in Cam's QR code). The room's tag tells the relays
 * which events go together and nothing else; every message is AES-256-GCM sealed with a key only
 * a paired phone can make, and stamped with its time, so relays can neither read nor forge one.
 */
class RemoteRoom(secret: String) {
    private val key: ByteArray = hkdf(secret.toByteArray(Charsets.UTF_8), "orcahandy-remote".toByteArray(), "seal".toByteArray())

    /** The tag the room's events carry ("t"): from the secret, and telling nothing about it. */
    val tag: String = NostrEvent.hex(hkdf(secret.toByteArray(Charsets.UTF_8), "orcahandy-remote".toByteArray(), "room".toByteArray())).take(32)

    fun seal(plain: String): String {
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(tag.toByteArray())
        return CamRtspServer.base64(nonce + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    /** The message, or null when it wasn't sealed with this room's key (or was changed). */
    fun open(sealed: String): String? = runCatching {
        val bytes = CamHttpServer.base64Decode(sealed) ?: return null
        require(bytes.size > 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(tag.toByteArray())
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }.getOrNull()

    private companion object {
        val random = SecureRandom()

        /** HKDF-SHA256 (RFC 5869), 32 bytes. */
        fun hkdf(input: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
            val prk = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }.doFinal(input)
            return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }.doFinal(info + byteArrayOf(1))
        }
    }
}

/**
 * What OrcaHandy and Cam say to set up a link: who ([from] "viewer" or "cam", a [session] id each
 * link), the WebRTC offer and answer, ICE candidates, and goodbye. [sentAt] guards against replays.
 *
 * And the motion alerts (#45): a phone that wants them says "alerts" now and then (with [printing]
 * when it knows the printer is printing, so Cam keeps quiet), and Cam says "motion" with a small
 * [picture] (a base64 JPEG) when something moves near the idle printer. "alerts_test" asks for a
 * "motion_test" with the picture of now, whatever the printer does, to try the whole way.
 *
 * And the Cam's own timelapse away from home (#45): when the phone can't reach the Cam on the home
 * network, it asks for each picture ("timelapse_frame") and the print's end ("timelapse_finish") here,
 * with the print's [job]; the Cam answers each picture with "timelapse_count" and the [count] it has.
 * The video itself waits on the Cam until the phone is home.
 */
data class SignalMessage(
    val type: String,
    val from: String,
    val session: String,
    val sentAt: Long,
    val sdp: String? = null,
    val candidate: String? = null,
    val sdpMid: String? = null,
    val sdpMLineIndex: Int? = null,
    val picture: String? = null,
    val printing: Boolean? = null,
    val job: String? = null,
    val count: Int? = null,
    /** With "alerts": how sensitive the Cam's motion check is ("low", "normal", "high"). */
    val sensitivity: String? = null,
    /** With "power": what is wrong with the Cam's power ("unplugged", "low", "falling"), and its battery. */
    val problem: String? = null,
    val battery: Int? = null,
) {
    fun encode(): String = Json.write(
        buildMap {
            put("type", type)
            put("from", from)
            put("session", session)
            put("sent_at", sentAt)
            sdp?.let { put("sdp", it) }
            candidate?.let { put("candidate", it) }
            sdpMid?.let { put("sdp_mid", it) }
            sdpMLineIndex?.let { put("sdp_mline_index", it) }
            picture?.let { put("picture", it) }
            printing?.let { put("printing", it) }
            job?.let { put("job", it) }
            count?.let { put("count", it) }
            sensitivity?.let { put("sensitivity", it) }
            problem?.let { put("problem", it) }
            battery?.let { put("battery", it) }
        },
    )

    companion object {
        val TYPES = setOf(
            "hello", "offer", "answer", "ice", "bye", "alerts", "alerts_off", "motion", "alerts_test", "motion_test", "power",
            "timelapse_frame", "timelapse_finish", "timelapse_count",
        )

        val SENSITIVITIES = setOf("low", "normal", "high")
        val POWER_PROBLEMS = setOf("unplugged", "low", "falling")

        fun decode(text: String): SignalMessage? = runCatching {
            val m = Json.parse(text) as Map<*, *>
            val type = m["type"] as String
            require(type in TYPES)
            SignalMessage(
                type = type,
                from = (m["from"] as String).also { require(it == "viewer" || it == "cam") },
                session = (m["session"] as String).also { require(it.length in 8..64) },
                sentAt = (m["sent_at"] as Number).toLong(),
                sdp = m["sdp"] as String?,
                candidate = m["candidate"] as String?,
                sdpMid = m["sdp_mid"] as String?,
                sdpMLineIndex = (m["sdp_mline_index"] as Number?)?.toInt(),
                picture = m["picture"] as String?,
                printing = m["printing"] as Boolean?,
                job = (m["job"] as String?)?.also { require(CamTimelapseIds.valid(it)) },
                count = (m["count"] as Number?)?.toInt(),
                sensitivity = (m["sensitivity"] as String?)?.takeIf { it in SENSITIVITIES },
                problem = (m["problem"] as String?)?.also { require(it in POWER_PROBLEMS) },
                battery = (m["battery"] as Number?)?.toInt()?.takeIf { it in 0..100 },
            )
        }.getOrNull()
    }
}
