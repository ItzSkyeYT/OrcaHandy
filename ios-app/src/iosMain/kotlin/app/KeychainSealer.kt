@file:OptIn(ExperimentalForeignApi::class)

// KeystoreSealer on iOS (Android seals printer records, access codes included, with a Keystore key): a random
// 64-byte key kept in the Keychain (this device only, after first unlock), and each record sealed with AES-256-CBC
// and an HMAC-SHA256 over the IV and ciphertext (encrypt then MAC), both from CommonCrypto. If the Keychain refuses
// (an unsigned build may not reach it), records fall back to Base64 and the log says so. (OrcaHandy on iOS.)
package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.secureRandomBytes
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.uint8_tVar
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
class KeystoreSealer(private val alias: String = "orca_mobile_printers_v1") {
    private val key: ByteArray? by lazy { loadOrMakeKey() }

    fun seal(plain: ByteArray): String {
        val k = key ?: run {
            android.util.Log.w("Sealer", "Keychain unavailable: kept in the app's sandbox unencrypted")
            return "b64:" + Base64.encode(plain)
        }
        val iv = secureRandomBytes(16)
        val cipher = aes(kCCEncrypt, k.copyOfRange(0, 32), iv, plain) ?: error("encryption failed")
        val mac = hmac(k.copyOfRange(32, 64), iv + cipher)
        return "ks1:" + Base64.encode(iv + cipher + mac)
    }

    fun open(sealed: String): ByteArray {
        if (sealed.startsWith("b64:")) return Base64.decode(sealed.removePrefix("b64:"))
        require(sealed.startsWith("ks1:")) { "unknown record" }
        val k = key ?: error("Keychain unavailable")
        val all = Base64.decode(sealed.removePrefix("ks1:"))
        require(all.size >= 16 + 16 + 32) { "short record" }
        val iv = all.copyOfRange(0, 16)
        val cipher = all.copyOfRange(16, all.size - 32)
        val mac = all.copyOfRange(all.size - 32, all.size)
        val expected = hmac(k.copyOfRange(32, 64), iv + cipher)
        require(mac.contentEquals(expected)) { "record was changed" }
        return aes(kCCDecrypt, k.copyOfRange(0, 32), iv, cipher) ?: error("decryption failed")
    }

    // ---------------------------------------------------------------- the Keychain

    private fun query(): CFMutableDictionaryRef? {
        val q = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        CFDictionarySetValue(q, kSecClass, kSecClassGenericPassword)
        val service = CFStringCreateWithCString(null, SERVICE, kCFStringEncodingUTF8)
        val account = CFStringCreateWithCString(null, alias, kCFStringEncodingUTF8)
        CFDictionarySetValue(q, kSecAttrService, service)
        CFDictionarySetValue(q, kSecAttrAccount, account)
        CFRelease(service)
        CFRelease(account)
        return q
    }

    private fun loadOrMakeKey(): ByteArray? = runCatching {
        read() ?: run {
            val fresh = secureRandomBytes(64)
            if (write(fresh)) read() else null
        }
    }.getOrNull()

    private fun read(): ByteArray? = memScoped {
        val q = query() ?: return null
        CFDictionarySetValue(q, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(q, kSecMatchLimit, kSecMatchLimitOne)
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(q, result.ptr)
        CFRelease(q)
        if (status != errSecSuccess) return null
        val data: CFDataRef = result.value?.reinterpret() ?: return null
        val bytes = CFDataGetBytePtr(data)?.readBytes(CFDataGetLength(data).toInt())
        CFRelease(data)
        bytes?.takeIf { it.size == 64 }
    }

    private fun write(bytes: ByteArray): Boolean {
        val q = query() ?: return false
        val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret<uint8_tVar>(), bytes.size.convert()) }
        CFDictionarySetValue(q, kSecValueData, data)
        CFDictionarySetValue(q, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        val status = SecItemAdd(q, null)
        CFRelease(data)
        CFRelease(q)
        if (status != errSecSuccess) android.util.Log.w("Sealer", "Keychain refused the key (OSStatus $status)")
        return status == errSecSuccess
    }

    // ---------------------------------------------------------------- CommonCrypto

    private fun aes(operation: UInt, key: ByteArray, iv: ByteArray, input: ByteArray): ByteArray? = memScoped {
        val out = ByteArray(input.size + 32)
        val moved = alloc<platform.posix.size_tVar>()
        val status = key.usePinned { k ->
            iv.usePinned { v ->
                out.usePinned { o ->
                    val data = if (input.isEmpty()) ByteArray(1) else input
                    data.usePinned { i ->
                        CCCrypt(
                            operation, kCCAlgorithmAES, kCCOptionPKCS7Padding,
                            k.addressOf(0), key.size.convert(), v.addressOf(0),
                            i.addressOf(0), input.size.convert(),
                            o.addressOf(0), out.size.convert(), moved.ptr,
                        )
                    }
                }
            }
        }
        if (status != kCCSuccess) null else out.copyOf(moved.value.toInt())
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(32)
        key.usePinned { k ->
            (if (data.isEmpty()) ByteArray(1) else data).usePinned { d ->
                out.usePinned { o -> CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.convert(), d.addressOf(0), data.size.convert(), o.addressOf(0)) }
            }
        }
        return out
    }

    private companion object {
        const val SERVICE = "dev.skye.orcahandy.sealer"
    }
}
