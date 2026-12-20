package dev.skye.orcahandy.core

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Issue #30: the printers (access codes and pinned certificates included), the cameras and the settings in
 * one file, to move to a new phone. The whole file is encrypted with a password the user picks: AES-256-GCM,
 * the key from PBKDF2-HMAC-SHA256 over the password and a random salt; the header (format, iterations,
 * salt, nonce) is authenticated with it. The Bambu account is not in it (sign in again on the new phone).
 *
 * File: "OHX1" | iterations (4 bytes) | salt (16) | nonce (12) | ciphertext and tag.
 */
object PhoneMove {
    data class Contents(
        val printers: List<LanPrinterConfig>,
        /** The camera setup as [dev.skye.orcahandy.core.camera.CameraConfigCodec] writes it, or null. */
        val cameras: String?,
        /** The app's settings, by preference key: String, Boolean or Long values only. */
        val settings: Map<String, Any>,
        /** The print queue as [PrintQueue.toJson] writes it, or null. */
        val queue: String? = null,
    )

    /** The password is wrong, or the file isn't an OrcaHandy export (they can't be told apart, by design). */
    class CannotOpen(message: String) : Exception(message)

    const val FILE_NAME = "orcahandy-backup.ohx"
    const val MIN_PASSWORD = 8

    private val MAGIC = "OHX1".toByteArray(Charsets.US_ASCII)
    private const val ITERATIONS = 210_000
    private const val MAX_ITERATIONS = 5_000_000
    private const val SALT = 16
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private const val MAX_FILE = 4 * 1024 * 1024
    private const val MAX_PRINTERS = 64

    fun export(contents: Contents, password: CharArray, random: SecureRandom = SecureRandom(), iterations: Int = ITERATIONS): ByteArray {
        require(password.size >= MIN_PASSWORD) { "a password of at least $MIN_PASSWORD characters" }
        val salt = ByteArray(SALT).also(random::nextBytes)
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val header = ByteBuffer.allocate(MAGIC.size + 4 + SALT + NONCE).put(MAGIC).putInt(iterations).put(salt).put(nonce).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        return header + cipher.doFinal(encode(contents).toByteArray(Charsets.UTF_8))
    }

    fun import(file: ByteArray, password: CharArray): Contents {
        val headerSize = MAGIC.size + 4 + SALT + NONCE
        if (file.size < headerSize + TAG_BITS / 8 || file.size > MAX_FILE || !file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw CannotOpen("This isn't an OrcaHandy export.")
        }
        val buffer = ByteBuffer.wrap(file)
        buffer.position(MAGIC.size)
        val iterations = buffer.int
        if (iterations !in 10_000..MAX_ITERATIONS) throw CannotOpen("This isn't an OrcaHandy export.")
        val salt = ByteArray(SALT).also { buffer.get(it) }
        val nonce = ByteArray(NONCE).also { buffer.get(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(file, 0, headerSize)
        val plain = try {
            cipher.doFinal(file, headerSize, file.size - headerSize)
        } catch (wrong: AEADBadTagException) {
            OrcaLog.w("OrcaMove", "restore: wrong password, or the file was changed")
            throw CannotOpen("Wrong password, or the file was changed.")
        }
        return decode(String(plain, Charsets.UTF_8))
    }

    private fun key(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    internal fun encode(contents: Contents): String = JsonValue.Obj(
        linkedMapOf(
            "v" to JsonValue.Num("1"),
            "printers" to JsonValue.Arr(
                contents.printers.map { p ->
                    JsonValue.Obj(
                        linkedMapOf<String, JsonValue>(
                            "id" to JsonValue.Str(p.id),
                            "name" to JsonValue.Str(p.name),
                            "host" to JsonValue.Str(p.host),
                            "serial" to JsonValue.Str(p.serial),
                            "access_code" to JsonValue.Str(p.accessCode),
                        ) + (p.certificateSha256?.let { mapOf("pin" to JsonValue.Str(it)) } ?: emptyMap()),
                    )
                },
            ),
            "settings" to JsonValue.Obj(
                LinkedHashMap(
                    contents.settings.mapNotNull { (key, value) ->
                        when (value) {
                            is String -> key to JsonValue.Str(value)
                            is Boolean -> key to JsonValue.Bool(value)
                            is Int, is Long -> key to JsonValue.Num(value.toString())
                            else -> null
                        }
                    }.toMap(),
                ),
            ),
        ) + (contents.cameras?.let { mapOf("cameras" to JsonValue.Str(it)) } ?: emptyMap()) +
            (contents.queue?.let { mapOf("queue" to JsonValue.Str(it)) } ?: emptyMap()),
    ).render()

    internal fun decode(json: String): Contents {
        val root = (runCatching { StrictJsonParser.parse(json, maxDepth = 8) }.logFailure("OrcaMove", "restore: reading the export").getOrNull() as? JsonValue.Obj)?.fields
            ?: throw CannotOpen("The export is damaged.")
        if ((root["v"] as? JsonValue.Num)?.asLongOrNull() != 1L) throw CannotOpen("This export is from a newer OrcaHandy.")
        fun JsonValue?.str() = (this as? JsonValue.Str)?.value
        val printers = (root["printers"] as? JsonValue.Arr)?.items.orEmpty().take(MAX_PRINTERS).mapNotNull { item ->
            val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
            runCatching {
                LanPrinterConfig(
                    id = f["id"].str()!!,
                    name = f["name"].str().orEmpty(),
                    host = f["host"].str()!!,
                    serial = f["serial"].str()!!,
                    accessCode = f["access_code"].str()!!,
                    certificateSha256 = f["pin"].str(),
                )
            }.logFailure("OrcaMove", "restore: reading one printer of the export").getOrNull()
        }
        val settings = (root["settings"] as? JsonValue.Obj)?.fields.orEmpty().mapNotNull { (key, value) ->
            when (value) {
                is JsonValue.Str -> key to value.value
                is JsonValue.Bool -> key to value.value
                is JsonValue.Num -> value.asLongOrNull()?.let { key to it }
                else -> null
            }
        }.toMap()
        return Contents(printers, root["cameras"].str(), settings, root["queue"].str())
    }
}
