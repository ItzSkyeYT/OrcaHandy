package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.log.OrcaLog
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.MifareClassic
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import dev.skye.orcahandy.core.stats.BambuTag
import dev.skye.orcahandy.core.stats.BambuTagKeys
import dev.skye.orcahandy.core.stats.SpoolTags
import java.io.IOException

/** True when this phone can read NFC tags (and NFC is on). */
@Composable
fun nfcReady(): Boolean = NfcAdapter.getDefaultAdapter(LocalContext.current)?.isEnabled == true

/**
 * While [listening], the phone reads the NFC tag held to it (#12) and hands over the spool it
 * describes: a Bambu roll's own tag ([BambuTag]), OpenPrintTag or OpenSpool ([SpoolTags]). Without a spool,
 * `problem` says why in words for the screen: not a spool's tag, not read to the end, or a kind this phone can't
 * read. Reader mode, so Android doesn't open another app for the tag meanwhile.
 */
@Composable
fun SpoolTagReader(listening: Boolean, onRead: (spool: SpoolTags.TagSpool?, stickerId: String?, problem: String?) -> Unit) {
    val context = LocalContext.current
    DisposableEffect(listening) {
        val activity = context.findActivity()
        val adapter = NfcAdapter.getDefaultAdapter(context)
        if (!listening || activity == null || adapter == null) return@DisposableEffect onDispose { }
        val main = Handler(Looper.getMainLooper())
        adapter.enableReaderMode(
            activity,
            { tag ->
                val read = if (isMifareClassic(tag)) readBambu(tag) else readNdef(tag)
                Log.i("OrcaSpoolTag", "tag read: ${read.spool?.format ?: read.problem}")
                // A Bambu roll has two tags with different ids: it goes by its own id, not by a sticker's.
                main.post { onRead(read.spool, if (read.spool?.spoolId == null) stickerIdOf(tag.id) else null, read.problem) }
            },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V,
            null,
        )
        onDispose { runCatching { adapter.disableReaderMode(activity) } }
    }
}

private class TagRead(val spool: SpoolTags.TagSpool?, val problem: String? = null)

private const val NOT_A_SPOOL = "Not a spool tag."
private const val MOVED = "Tag moved. Hold the phone still."

private fun readNdef(tag: Tag): TagRead = try {
    val ndef = Ndef.get(tag)
    if (ndef == null) {
        TagRead(null, NOT_A_SPOOL)
    } else {
        ndef.connect()
        try {
            val message = ndef.ndefMessage ?: ndef.cachedNdefMessage
            SpoolTags.read(
                message?.records.orEmpty()
                    .filter { it.tnf == NdefRecord.TNF_MIME_MEDIA }
                    .map { String(it.type, Charsets.US_ASCII) to it.payload },
            )?.let { TagRead(it) } ?: TagRead(null, NOT_A_SPOOL)
        } finally {
            runCatching { ndef.close() }
        }
    }
} catch (e: IOException) {
    Log.w("OrcaSpoolTag", "tag not read: ${e.javaClass.simpleName}")
    TagRead(null, MOVED)
} catch (e: Exception) {
    Log.w("OrcaSpoolTag", "tag not read: ${e.javaClass.simpleName}")
    TagRead(null, NOT_A_SPOOL)
}

/** The kind of tag in Bambu's rolls, whether or not this phone's NFC can open it (a 1K or 4K by its SAK). */
private fun isMifareClassic(tag: Tag): Boolean =
    MifareClassic::class.java.name in tag.techList || NfcA.get(tag)?.sak?.toInt() in listOf(0x08, 0x18)

/** A Bambu roll's tag, each sector opened with its own key ([BambuTagKeys]). Nothing is ever written to it. */
private fun readBambu(tag: Tag): TagRead {
    val classic = MifareClassic.get(tag)
        ?: return TagRead(null, "This phone can't read Bambu tags (MIFARE Classic).")
    val keys = BambuTagKeys.of(tag.id)
    return try {
        classic.connect()
        val blocks = HashMap<Int, ByteArray>()
        for (sector in BambuTag.SECTORS) {
            // Its own key opens it or it isn't Bambu's; a refusal after the first sector is the tag slipping away.
            if (!classic.authenticateSectorWithKeyA(sector, keys[sector])) {
                OrcaLog.i("OrcaSpoolTag", "Bambu tag: sector $sector refused its key (${if (sector == 0) "not a Bambu tag" else "tag moved"})")
                return TagRead(null, if (sector == 0) NOT_A_SPOOL else MOVED)
            }
            for (block in BambuTag.blocksOf(sector)) blocks[block] = classic.readBlock(block)
        }
        BambuTag.read(blocks)?.let { TagRead(it) } ?: TagRead(null, NOT_A_SPOOL)
    } catch (e: IOException) {
        Log.w("OrcaSpoolTag", "Bambu tag not read: ${e.javaClass.simpleName}")
        TagRead(null, MOVED)
    } catch (e: Exception) {
        Log.w("OrcaSpoolTag", "Bambu tag not read: ${e.javaClass.simpleName}")
        TagRead(null, NOT_A_SPOOL)
    } finally {
        runCatching { classic.close() }
    }
}

/** A tag's id as kept on a spool, or null when it can't identify the sticker (too short, or random: 0x08...). */
internal fun stickerIdOf(id: ByteArray?): String? =
    id?.takeIf { it.size >= 4 && (it[0].toInt() and 0xFF) != 0x08 }?.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * While [message] is set, the phone writes it to the NFC sticker held to it (#12: a tag for a spool that has
 * none) and says how it went: written, or why not (read-only, too small, not a tag it can write).
 */
@Composable
fun SpoolTagWriter(message: android.nfc.NdefMessage?, onDone: (result: String, writtenStickerId: String?) -> Unit) {
    val context = LocalContext.current
    DisposableEffect(message) {
        val activity = context.findActivity()
        val adapter = NfcAdapter.getDefaultAdapter(context)
        if (message == null || activity == null || adapter == null) return@DisposableEffect onDispose { }
        val main = Handler(Looper.getMainLooper())
        adapter.enableReaderMode(
            activity,
            { tag ->
                val size = message.toByteArray().size
                val result = runCatching {
                    val ndef = Ndef.get(tag)
                    if (ndef != null) {
                        ndef.connect()
                        try {
                            when {
                                !ndef.isWritable -> "This tag is locked (read-only)."
                                ndef.maxSize < size -> "Tag too small. Use an NTAG215 or larger."
                                else -> { ndef.writeNdefMessage(message); "Written." }
                            }
                        } finally {
                            runCatching { ndef.close() }
                        }
                    } else {
                        val blank = android.nfc.tech.NdefFormatable.get(tag) ?: return@runCatching "This tag can't hold spool data."
                        blank.connect()
                        try {
                            blank.format(message)
                            "Written."
                        } finally {
                            runCatching { blank.close() }
                        }
                    }
                }.logFailure("OrcaSpoolTag", "writing a spool tag").getOrElse { "Couldn't write the tag. Hold it still and retry." }
                Log.i("OrcaSpoolTag", "tag write: $result")
                main.post { onDone(result, stickerIdOf(tag.id)?.takeIf { result == "Written." }) }
            },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V,
            null,
        )
        onDispose { runCatching { adapter.disableReaderMode(activity) } }
    }
}

