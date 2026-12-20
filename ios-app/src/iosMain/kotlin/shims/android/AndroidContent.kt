// android.content on iOS: a Context whose SharedPreferences live in NSUserDefaults (one prefix per file name),
// and the clipboard on UIPasteboard. Enough for what Android's screens and stores ask of them. (OrcaHandy on iOS.)
package android.content

import java.io.File
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIPasteboard

abstract class Context {
    open val applicationContext: Context get() = this

    open val filesDir: File get() = File(NSHomeDirectory() + "/Library/Application Support/OrcaHandy").also { it.mkdirs() }
    open val cacheDir: File get() = File(NSHomeDirectory() + "/Library/Caches/OrcaHandy").also { it.mkdirs() }
    open val packageName: String get() = "dev.skye.orcahandy"

    /** The APK's assets (the emulator's guest); an iOS app has none of Android's. */
    val assets: AssetManager get() = AssetManager

    fun getSharedPreferences(name: String, @Suppress("UNUSED_PARAMETER") mode: Int): SharedPreferences = DefaultsPreferences.named(name)

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getSystemService(type: java.lang.Class<T>): T? = when (type.kotlin) {
        ClipboardManager::class -> ClipboardManager as T
        else -> null
    }

    /** getSystemService(Context.WIFI_SERVICE) and friends. */
    fun getSystemService(name: String): Any? = when (name) {
        WIFI_SERVICE -> android.net.wifi.WifiManager()
        CLIPBOARD_SERVICE -> ClipboardManager
        else -> null
    }

    companion object {
        const val MODE_PRIVATE = 0
        const val WIFI_SERVICE = "wifi"
        const val CLIPBOARD_SERVICE = "clipboard"
    }
}

interface SharedPreferences {
    fun getString(key: String, default: String?): String?
    fun getStringSet(key: String, default: Set<String>?): Set<String>?
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getFloat(key: String, default: Float): Float
    fun getBoolean(key: String, default: Boolean): Boolean
    fun contains(key: String): Boolean
    val all: Map<String, *>
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** One SharedPreferences file as NSUserDefaults keys "<file>/<key>". Strings, numbers and booleans keep their types. */
private class DefaultsPreferences(private val name: String) : SharedPreferences {
    private val defaults = NSUserDefaults.standardUserDefaults
    private fun k(key: String) = "$name/$key"

    override fun getString(key: String, default: String?): String? = defaults.stringForKey(k(key)) ?: default
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? =
        defaults.stringArrayForKey(k(key))?.map { it.toString() }?.toSet() ?: default
    override fun getInt(key: String, default: Int): Int = if (contains(key)) defaults.integerForKey(k(key)).toInt() else default
    override fun getLong(key: String, default: Long): Long = if (contains(key)) defaults.integerForKey(k(key)) else default
    override fun getFloat(key: String, default: Float): Float = if (contains(key)) defaults.floatForKey(k(key)) else default
    override fun getBoolean(key: String, default: Boolean): Boolean = if (contains(key)) defaults.boolForKey(k(key)) else default
    override fun contains(key: String): Boolean = defaults.objectForKey(k(key)) != null
    override val all: Map<String, *>
        get() = defaults.dictionaryRepresentation().entries
            .mapNotNull { (key, value) -> (key as? String)?.takeIf { it.startsWith("$name/") }?.let { it.removePrefix("$name/") to value } }
            .toMap()

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = ArrayList<() -> Unit>()
        override fun putString(key: String, value: String?) = also { changes += { if (value == null) defaults.removeObjectForKey(k(key)) else defaults.setObject(value, k(key)) } }
        override fun putStringSet(key: String, value: Set<String>?) = also { changes += { if (value == null) defaults.removeObjectForKey(k(key)) else defaults.setObject(value.toList(), k(key)) } }
        override fun putInt(key: String, value: Int) = also { changes += { defaults.setInteger(value.toLong(), k(key)) } }
        override fun putLong(key: String, value: Long) = also { changes += { defaults.setInteger(value, k(key)) } }
        override fun putFloat(key: String, value: Float) = also { changes += { defaults.setFloat(value, k(key)) } }
        override fun putBoolean(key: String, value: Boolean) = also { changes += { defaults.setBool(value, k(key)) } }
        override fun remove(key: String) = also { changes += { defaults.removeObjectForKey(k(key)) } }
        override fun clear() = also { changes += { all.keys.forEach { defaults.removeObjectForKey(k(it)) } } }
        override fun apply() {
            changes.forEach { it() }
            changes.clear()
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
    }

    companion object {
        private val files = HashMap<String, DefaultsPreferences>()
        fun named(name: String): SharedPreferences = files.getOrPut(name) { DefaultsPreferences(name) }
    }
}

object ClipboardManager {
    fun setPrimaryClip(clip: ClipData) {
        UIPasteboard.generalPasteboard.string = clip.text.toString()
    }

    val primaryClip: ClipData? get() = UIPasteboard.generalPasteboard.string?.let { ClipData.newPlainText("", it) }
}

class ClipData private constructor(val label: CharSequence, val text: CharSequence) {
    fun getItemAt(@Suppress("UNUSED_PARAMETER") index: Int): Item = Item(text)
    val itemCount: Int get() = 1

    class Item(val text: CharSequence) {
        fun coerceToText(@Suppress("UNUSED_PARAMETER") context: Context): CharSequence = text
    }

    companion object {
        fun newPlainText(label: CharSequence, text: CharSequence): ClipData = ClipData(label, text)
    }
}

object AssetManager {
    fun open(name: String): java.io.InputStream = throw java.io.FileNotFoundException(name)
}
