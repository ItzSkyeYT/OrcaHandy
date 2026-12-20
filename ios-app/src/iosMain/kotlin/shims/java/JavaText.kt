// java.text.Normalizer on Foundation's Unicode normalisation (settings search folds accents with NFD).
package java.text

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCanonicalMapping

object Normalizer {
    enum class Form { NFD, NFC, NFKD, NFKC }

    @Suppress("CAST_NEVER_SUCCEEDS")
    fun normalize(text: CharSequence, form: Form): String {
        val ns = text.toString() as NSString
        return when (form) {
            Form.NFD, Form.NFKD -> ns.decomposedStringWithCanonicalMapping
            Form.NFC, Form.NFKC -> ns.precomposedStringWithCanonicalMapping
        }
    }
}
