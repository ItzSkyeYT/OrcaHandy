package dev.skye.orcahandy.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.LanPrinterConfigCodec
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals small secrets with an AES-256-GCM key that is generated inside the
 * Android Keystore and never leaves it.
 */
class KeystoreSealer(private val alias: String = "orca_mobile_printers_v1") {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        OrcaLog.i(LogWords.PRINTER, "vault: making a new Keystore key ($alias)")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    fun seal(plain: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(plain)
        return Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    fun open(sealed: String): ByteArray {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/**
 * The printers this phone connects to, encrypted at rest.
 *
 * Each printer's whole connection record (address, serial number, access code,
 * pinned certificate) is sealed as one blob, so nothing about it is readable
 * from the app's files. Backups are disabled for the app, and the Keystore key
 * cannot be exported, so the records stay on this device.
 */
class PrinterVault(context: Context, private val sealer: KeystoreSealer = KeystoreSealer()) {
    private val prefs = context.getSharedPreferences("orca_mobile_printers", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): List<LanPrinterConfig> = ids().mapNotNull { id ->
        val sealed = prefs.getString(recordKey(id), null) ?: run {
            OrcaLog.w(LogWords.PRINTER, "vault: printer record $id is listed but missing")
            return@mapNotNull null
        }
        // A record that cannot be opened (for example after the Keystore was
        // reset) is skipped rather than crashing the app; it can be re-added.
        runCatching { LanPrinterConfigCodec.decode(String(sealer.open(sealed), Charsets.UTF_8)) }
            .logFailure(LogWords.PRINTER, "vault: opening printer record $id (skipped, it can be added again)", OrcaLog.Level.ERROR).getOrNull()
    }.also { OrcaLog.i(LogWords.PRINTER, "vault: loaded ${it.size} printer(s)") }

    @Synchronized
    fun save(config: LanPrinterConfig) {
        val sealed = sealer.seal(LanPrinterConfigCodec.encode(config).toByteArray(Charsets.UTF_8))
        val ids = ids().toMutableList().apply { if (config.id !in this) add(config.id) }
        OrcaLog.i(LogWords.PRINTER, "vault: saving ${config.name} ${Redact.serial(config.serial)} (access code ${Redact.presence(config.accessCode)}, pin ${Redact.presence(config.certificateSha256)})")
        prefs.edit()
            .putString(recordKey(config.id), sealed)
            .putString(KEY_IDS, ids.joinToString(","))
            .apply()
    }

    @Synchronized
    fun remove(id: String) {
        OrcaLog.i(LogWords.PRINTER, "vault: removing printer record $id")
        prefs.edit()
            .remove(recordKey(id))
            .putString(KEY_IDS, ids().filter { it != id }.joinToString(","))
            .apply()
    }

    private fun ids(): List<String> = prefs.getString(KEY_IDS, "").orEmpty().split(",").filter { it.isNotBlank() }

    private fun recordKey(id: String) = "printer.$id"

    private companion object {
        const val KEY_IDS = "ids"
    }
}
