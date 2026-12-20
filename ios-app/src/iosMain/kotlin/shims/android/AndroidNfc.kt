// android.nfc stand-ins: spool tags need Core NFC, which the simulator lacks and free Apple IDs can't sign for,
// so the Spools screen's tag buttons stay hidden on iOS (SpoolTagReader.nfcReady is false). (OrcaHandy on iOS.)
package android.nfc

class NdefRecord private constructor(val type: String, val payload: ByteArray) {
    companion object {
        fun createMime(mimeType: String, data: ByteArray): NdefRecord = NdefRecord(mimeType, data)
    }
}

class NdefMessage(vararg val records: NdefRecord)
