package dev.skye.orcahandy.camcore.remote

import java.security.MessageDigest

/** A signed Nostr event (NIP-01). */
data class NostrEvent(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String,
) {
    fun toJson(): String = Json.write(
        linkedMapOf("id" to id, "pubkey" to pubkey, "created_at" to createdAt, "kind" to kind, "tags" to tags, "content" to content, "sig" to sig),
    )

    /** True when [id] is the event's hash and [sig] its author's signature. */
    fun isValid(): Boolean = runCatching {
        val hash = hashOf(pubkey, createdAt, kind, tags, content)
        hex(hash) == id && Schnorr.verify(hash, unhex(pubkey), unhex(sig))
    }.getOrDefault(false)

    companion object {
        /** NIP-100's ephemeral kind for WebRTC signalling: relays pass it on and keep nothing. */
        const val SIGNAL_KIND = 25050

        fun create(secretKey: ByteArray, kind: Int, tags: List<List<String>>, content: String, createdAt: Long = System.currentTimeMillis() / 1000): NostrEvent {
            val pubkey = hex(Schnorr.publicKey(secretKey))
            val hash = hashOf(pubkey, createdAt, kind, tags, content)
            return NostrEvent(hex(hash), pubkey, createdAt, kind, tags, content, hex(Schnorr.sign(hash, secretKey)))
        }

        /** An event from a relay's JSON object, or null when it isn't one. */
        fun fromMap(map: Map<*, *>): NostrEvent? = runCatching {
            NostrEvent(
                id = map["id"] as String,
                pubkey = map["pubkey"] as String,
                createdAt = (map["created_at"] as Number).toLong(),
                kind = (map["kind"] as Number).toInt(),
                tags = (map["tags"] as List<*>).map { tag -> (tag as List<*>).map { it as String } },
                content = map["content"] as String,
                sig = map["sig"] as String,
            )
        }.getOrNull()

        private fun hashOf(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(Json.write(listOf(0, pubkey, createdAt, kind, tags, content)).toByteArray(Charsets.UTF_8))

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        fun unhex(text: String): ByteArray {
            require(text.length % 2 == 0)
            return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
