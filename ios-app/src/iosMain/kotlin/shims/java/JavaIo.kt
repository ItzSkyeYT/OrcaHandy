@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

// java.io.File on Foundation's file manager, for the app's own files (OrcaHandy on iOS).
package java.io

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

class File(val path: String) {
    constructor(parent: File?, child: String) : this(if (parent == null) child else parent.path.trimEnd('/') + "/" + child)
    constructor(parent: String?, child: String) : this(if (parent == null) child else parent.trimEnd('/') + "/" + child)

    val name: String get() = path.trimEnd('/').substringAfterLast('/')
    val nameWithoutExtension: String get() = name.substringBeforeLast('.')
    val extension: String get() = name.substringAfterLast('.', "")
    val absolutePath: String get() = path
    val parent: String? get() = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { null }
    val parentFile: File? get() = parent?.let(::File)

    fun exists(): Boolean = NSFileManager.defaultManager.fileExistsAtPath(path)
    /** Properties, as Kotlin sees Java's isFile() and isDirectory(). */
    val isFile: Boolean get() = exists() && !isDirectory
    val isDirectory: Boolean get() = NSFileManager.defaultManager.contentsOfDirectoryAtPath(path, null) != null
    fun delete(): Boolean = NSFileManager.defaultManager.removeItemAtPath(path, null)
    fun mkdirs(): Boolean = NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)

    fun length(): Long = (attributes()?.get(NSFileSize) as? Number)?.toLong() ?: 0L
    fun setLastModified(ms: Long): Boolean = NSFileManager.defaultManager.setAttributes(
        mapOf<Any?, Any?>(NSFileModificationDate to platform.Foundation.NSDate.dateWithTimeIntervalSince1970(ms / 1000.0)), path, null,
    )

    fun lastModified(): Long = ((attributes()?.get(NSFileModificationDate) as? NSDate)?.timeIntervalSince1970?.times(1000))?.toLong() ?: 0L

    fun list(): Array<String>? = NSFileManager.defaultManager.contentsOfDirectoryAtPath(path, null)?.map { it.toString() }?.toTypedArray()
    fun listFiles(): Array<File>? = list()?.map { File(this, it) }?.toTypedArray()

    fun readBytes(): ByteArray {
        val data = NSData.dataWithContentsOfFile(path) ?: throw IOException("Can't read $path")
        val size = data.length.toInt()
        val out = ByteArray(size)
        if (size > 0) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return out
    }

    fun readText(): String = readBytes().decodeToString()
    fun readLines(): List<String> = readText().lines()

    fun writeBytes(bytes: ByteArray) {
        parentFile?.mkdirs()
        val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
        if (!data.writeToFile(path, atomically = true)) throw IOException("Can't write $path")
    }

    fun writeText(text: String) = writeBytes(text.encodeToByteArray())

    fun renameTo(target: File): Boolean {
        target.delete()
        return NSFileManager.defaultManager.moveItemAtPath(path, target.path, null)
    }

    private fun attributes(): Map<Any?, *>? = NSFileManager.defaultManager.attributesOfItemAtPath(path, null)

    override fun toString(): String = path
    override fun equals(other: Any?): Boolean = other is File && other.path == path
    override fun hashCode(): Int = path.hashCode()
}

typealias IOException = kotlinx.io.IOException

typealias Closeable = AutoCloseable

class FileNotFoundException(message: String?) : kotlinx.io.IOException(message)

/** An output stream; on iOS the app only writes them into memory (then a file). */
abstract class OutputStream : AutoCloseable {
    abstract fun write(b: Int)
    open fun write(bytes: ByteArray) = write(bytes, 0, bytes.size)
    open fun write(bytes: ByteArray, offset: Int, length: Int) {
        for (i in offset until offset + length) write(bytes[i].toInt())
    }
    open fun flush() = Unit
    override fun close() = Unit

    /** In memory, for MediaSaver. */
    class Bytes : OutputStream() {
        private val sink = dev.skye.orcahandy.core.ByteSink()
        override fun write(b: Int) = sink.write(b)
        override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, length)
        fun bytes(): ByteArray = sink.toByteArray()
    }

    companion object {
        fun toBytes(): Bytes = Bytes()
    }
}

abstract class InputStream : AutoCloseable {
    abstract fun read(): Int
    override fun close() = Unit

    open fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        var n = 0
        while (n < length) {
            val b = read()
            if (b < 0) break
            buffer[offset + n++] = b.toByte()
        }
        return if (n == 0) -1 else n
    }

    fun read(buffer: ByteArray): Int = read(buffer, 0, buffer.size)

    /** A member here: on the JVM it is kotlin.io's extension, imported by default. */
    fun bufferedReader(): BufferedReader = BufferedReader(this)
}

fun File.outputStream(): OutputStream = object : OutputStream() {
    private val sink = dev.skye.orcahandy.core.ByteSink()
    override fun write(b: Int) = sink.write(b)
    override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, length)
    override fun close() = this@outputStream.writeBytes(sink.toByteArray())
}

class BufferedReader(private val input: InputStream) : AutoCloseable {
    fun readText(): String {
        val sink = dev.skye.orcahandy.core.ByteSink()
        while (true) {
            val b = input.read()
            if (b < 0) break
            sink.write(b)
        }
        return sink.toByteArray().decodeToString()
    }

    override fun close() = input.close()
}

class ByteArrayInputStream(private val bytes: ByteArray) : InputStream() {
    private var at = 0
    override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() and 0xFF else -1
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (at >= bytes.size) return -1
        val n = minOf(length, bytes.size - at)
        bytes.copyInto(buffer, offset, at, at + n)
        at += n
        return n
    }
}

class ByteArrayOutputStream(initial: Int = 32) : OutputStream() {
    private val sink = dev.skye.orcahandy.core.ByteSink(initial)
    override fun write(b: Int) = sink.write(b)
    override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, length)
    fun size(): Int = sink.toByteArray().size
    fun toByteArray(): ByteArray = sink.toByteArray()
    fun toString(@Suppress("UNUSED_PARAMETER") charset: String): String = toByteArray().decodeToString()
    override fun toString(): String = toByteArray().decodeToString()
}
