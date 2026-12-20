// iOS stand-ins for the java.util classes Android's screens use (OrcaHandy on iOS).
package java.util

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
class UUID private constructor(private val uuid: Uuid) {
    val mostSignificantBits: Long get() = uuid.toLongs { most, _ -> most }
    val leastSignificantBits: Long get() = uuid.toLongs { _, least -> least }

    override fun toString(): String = uuid.toString()
    override fun equals(other: Any?): Boolean = other is UUID && other.uuid == uuid
    override fun hashCode(): Int = uuid.hashCode()

    companion object {
        fun randomUUID(): UUID = UUID(Uuid.random())
        fun fromString(text: String): UUID = UUID(Uuid.parse(text))
        fun nameUUIDFromBytes(bytes: ByteArray): UUID {
            val md5 = dev.skye.orcahandy.core.Digests.md5(bytes)
            md5[6] = ((md5[6].toInt() and 0x0f) or 0x30).toByte()
            md5[8] = ((md5[8].toInt() and 0x3f) or 0x80).toByte()
            return UUID(Uuid.fromByteArray(md5))
        }
    }
}

/** The app speaks English; only the tag matters to the screens. */
class Locale(val language: String, val country: String = "") {
    fun toLanguageTag(): String = if (country.isEmpty()) language else "$language-$country"
    override fun toString(): String = if (country.isEmpty()) language else "${language}_$country"
    override fun equals(other: Any?): Boolean = other is Locale && other.language == language && other.country == country
    override fun hashCode(): Int = language.hashCode() * 31 + country.hashCode()

    companion object {
        val ROOT = Locale("")
        val US = Locale("en", "US")
        val UK = Locale("en", "GB")
        val ENGLISH = Locale("en")
        val FRANCE = Locale("fr", "FR")
        fun getDefault(): Locale = US
    }
}
