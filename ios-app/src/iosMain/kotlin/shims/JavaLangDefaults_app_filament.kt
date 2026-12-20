@file:Suppress("unused", "NOTHING_TO_INLINE")

package dev.skye.orcahandy.app.filament

import dev.skye.orcahandy.shim.Charset
import dev.skye.orcahandy.shim.javaFormat
import kotlin.reflect.KClass
import java.lang.Class as JClass
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO as RealIO

internal object Math : dev.skye.orcahandy.shim.JavaMath()

internal object System : dev.skye.orcahandy.shim.JavaSystem()

internal typealias Thread = java.lang.Thread

internal typealias Runnable = java.lang.Runnable

internal typealias InterruptedException = java.lang.InterruptedException

internal val Charsets = dev.skye.orcahandy.shim.JavaCharsets

internal fun String(bytes: ByteArray, @Suppress("UNUSED_PARAMETER") charset: Charset): String = bytes.decodeToString()

internal fun String(bytes: ByteArray, offset: Int, length: Int, @Suppress("UNUSED_PARAMETER") charset: Charset): String =
    bytes.decodeToString(offset, offset + length)

internal fun String(bytes: ByteArray): String = bytes.decodeToString()

internal fun String.toByteArray(@Suppress("UNUSED_PARAMETER") charset: Charset): ByteArray = encodeToByteArray()

internal fun String.toByteArray(): ByteArray = encodeToByteArray()

/** `"%.1f".format(x)`: Java's printf for the conversions the screens use. */
internal fun String.format(vararg args: Any?): String = javaFormat(this, args)

internal fun String.format(@Suppress("UNUSED_PARAMETER") locale: java.util.Locale?, vararg args: Any?): String = javaFormat(this, args)

internal fun String.Companion.format(format: String, vararg args: Any?): String = javaFormat(format, args)

internal fun String.Companion.format(@Suppress("UNUSED_PARAMETER") locale: java.util.Locale?, format: String, vararg args: Any?): String =
    javaFormat(format, args)

/** `Foo::class.java`, for Context.getSystemService and log tags. */
internal val <T : Any> KClass<T>.java: JClass<T> get() = JClass(this)

/** `error.javaClass.simpleName` in log lines. */
@Suppress("UNCHECKED_CAST")
internal val <T : Any> T.javaClass: JClass<T> get() = JClass(this::class) as JClass<T>

/** @Synchronized and @Volatile come from kotlin.jvm, imported by default on the JVM only. */
/** No-op on iOS: the stores it marks update MutableStateFlows, which are atomic already. */
@Target(AnnotationTarget.FUNCTION)
internal annotation class Synchronized

internal typealias Volatile = kotlin.concurrent.Volatile

/** `Dispatchers.IO` without its import: on Kotlin/Native the member is internal and the extension needs importing. */
internal val Dispatchers.IO: CoroutineDispatcher get() = Dispatchers.RealIO
