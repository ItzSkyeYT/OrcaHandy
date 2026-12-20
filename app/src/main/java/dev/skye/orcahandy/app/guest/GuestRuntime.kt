package dev.skye.orcahandy.app.guest

import android.content.Context
import dev.skye.orcahandy.core.guest.GuestArchive
import dev.skye.orcahandy.core.log.OrcaLog
import java.io.File
import java.io.IOException

/**
 * The x86-64 guest: qemu-x86_64 (shipped as libqemu_x86_64.so and started
 * from nativeLibraryDir, the only place an app may start executables from)
 * running plugin-host with the bundled sysroot.
 */
class GuestRuntime(private val context: Context) {
    val root = File(context.filesDir, "guest")
    val sysroot = File(root, "sysroot")
    val pluginHost = File(root, "plugin-host")
    val certDir = File(root, "cert")
    val emulator = File(context.applicationInfo.nativeLibraryDir, "libqemu_x86_64.so")
    private val home = File(root, "home")
    private val tmp = File(context.cacheDir, "qemu-tmp")

    /** True when this build carries the emulator (built with -Porcamobile.emulatorDir). */
    fun isBundled(): Boolean =
        emulator.isFile && runCatching { context.assets.open(VERSION_ASSET).close() }.isSuccess

    /** Unpacks guest.zip when the bundled version changed and writes per-install files. */
    fun install(): String {
        val version = context.assets.open(VERSION_ASSET).bufferedReader().use { it.readText().trim() }
        val marker = File(root, ".version")
        if (!marker.isFile || marker.readText() != version) {
            OrcaLog.i(TAG, "guest: installing version $version (${if (marker.isFile) "an older one is there" else "first install"})")
            val staging = File(context.filesDir, "guest.new")
            staging.deleteRecursively()
            staging.mkdirs()
            context.assets.open(ZIP_ASSET).use { GuestArchive.extract(it, staging, setOf("plugin-host")) }
            File(staging, ".version").writeText(version)
            root.deleteRecursively()
            if (!staging.renameTo(root)) {
                OrcaLog.e(TAG, "guest: cannot move the unpacked files into place")
                throw IOException("cannot move the guest files into place")
            }
        }
        home.mkdirs()
        tmp.mkdirs()
        // The guest runs as this app's uid; give it a matching passwd entry.
        val uid = android.os.Process.myUid()
        File(sysroot, "etc/passwd").writeText("guest:x:$uid:$uid::${home.absolutePath}:/bin/sh\n")
        File(sysroot, "etc/group").writeText("guest:x:$uid:\n")
        return version
    }

    /** Starts plugin-host under the emulator. The caller owns the process. */
    fun start(): Process {
        OrcaLog.i(TAG, "guest: starting plugin-host under qemu")
        val builder = ProcessBuilder(emulator.absolutePath, "-L", sysroot.absolutePath, pluginHost.absolutePath)
        builder.environment().apply {
            clear()
            put("PATH", "/system/bin")
            // qemu writes its /proc emulation files here.
            put("TMPDIR", tmp.absolutePath)
            put("HOME", home.absolutePath)
            put("LANG", "C.UTF-8")
        }
        return builder.start()
    }

    private companion object {
        const val TAG = "OrcaGuest"
        const val VERSION_ASSET = "guest/guest.version"
        const val ZIP_ASSET = "guest/guest.zip"
    }
}
