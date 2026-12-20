// android.util.Log on iOS: the system log (NSLog), with the tag, as logcat shows it. (OrcaHandy on iOS.)
package android.util

import platform.Foundation.NSLog

object Log {
    private fun line(level: String, tag: String?, message: String, error: Throwable?): Int {
        val text = "$level/${tag ?: "OrcaHandy"}: $message" + (error?.let { " (${it::class.simpleName}: ${it.message})" } ?: "")
        // The text itself as the format, its % doubled: a Kotlin String isn't an Objective-C object for %@.
        NSLog(text.replace("%", "%%"))
        return 0
    }

    fun v(tag: String?, message: String): Int = line("V", tag, message, null)
    fun d(tag: String?, message: String): Int = line("D", tag, message, null)
    fun i(tag: String?, message: String): Int = line("I", tag, message, null)
    fun w(tag: String?, message: String): Int = line("W", tag, message, null)
    fun w(tag: String?, message: String, error: Throwable?): Int = line("W", tag, message, error)
    fun e(tag: String?, message: String): Int = line("E", tag, message, null)
    fun e(tag: String?, message: String, error: Throwable?): Int = line("E", tag, message, error)
}
