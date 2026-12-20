// iOS stand-ins for java.net.URLEncoder/URLDecoder (form encoding, as Java does it) and java.security.SecureRandom,
// which cam-core's CamPairing.kt calls. (OrcaHandy on iOS.)
package java.net

object URLEncoder {
    /** Java's form encoding: letters, digits and . - * _ stay; a space becomes +; the rest %XX of its UTF-8 bytes. */
    fun encode(s: String, @Suppress("UNUSED_PARAMETER") enc: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = (b.toInt() and 0xff)
            val ch = c.toChar()
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '*' || ch == '_' -> append(ch)
                ch == ' ' -> append('+')
                else -> {
                    append('%')
                    append("0123456789ABCDEF"[c shr 4])
                    append("0123456789ABCDEF"[c and 0xf])
                }
            }
        }
    }
}

object URLDecoder {
    /** Java's form decoding: + is a space, %XX runs are UTF-8 bytes; a broken escape throws as Java does. */
    fun decode(s: String, @Suppress("UNUSED_PARAMETER") enc: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when (ch) {
                '+' -> { out.append(' '); i++ }
                '%' -> {
                    val bytes = ArrayList<Byte>()
                    while (i < s.length && s[i] == '%') {
                        if (i + 2 >= s.length) throw IllegalArgumentException("URLDecoder: Incomplete trailing escape (%) pattern")
                        val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                            ?: throw IllegalArgumentException("URLDecoder: Illegal hex characters in escape (%) pattern")
                        bytes.add(v.toByte())
                        i += 3
                    }
                    out.append(bytes.toByteArray().decodeToString())
                }
                else -> { out.append(ch); i++ }
            }
        }
        return out.toString()
    }
}
