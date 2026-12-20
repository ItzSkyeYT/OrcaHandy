@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.skye.orcahandy.ios

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.Configuration
import androidx.compose.ui.window.ComposeUIViewController
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.PrintersViewModel
import dev.skye.orcahandy.app.ui.IosOrcaHandyApp
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.LanPrinterForm
import dev.skye.orcahandy.core.lan.LanPrinterProbe
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectBase
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toCValues
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import platform.Foundation.NSStringFromClass
import platform.Foundation.NSUserDefaults
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDelegateProtocol
import platform.UIKit.UIApplicationDelegateProtocolMeta
import platform.UIKit.UIApplicationMain
import platform.UIKit.UIResponder
import platform.UIKit.UIResponderMeta
import platform.UIKit.UIScreen
import platform.UIKit.UIWindow

/** OrcaHandy on iOS: a UIKit app whose one window shows Android's Compose screens (IosOrcaHandyApp). */
fun main(args: Array<String>) {
    memScoped {
        val argv = (listOf("OrcaHandy") + args).map { it.cstr.ptr }.toCValues()
        autoreleasepool {
            UIApplicationMain(args.size + 1, argv, null, NSStringFromClass(AppDelegate))
        }
    }
}

class AppDelegate : UIResponder, UIApplicationDelegateProtocol {
    companion object : UIResponderMeta(), UIApplicationDelegateProtocolMeta

    @ObjCObjectBase.OverrideInit
    constructor() : super()

    private var keptWindow: UIWindow? = null

    override fun window(): UIWindow? = keptWindow

    override fun setWindow(window: UIWindow?) {
        keptWindow = window
    }

    override fun application(application: UIApplication, didFinishLaunchingWithOptions: Map<Any?, *>?): Boolean {
        TestLaunch.selfTest()
        TestLaunch.addPrinterIfAsked()
        val window = UIWindow(frame = UIScreen.mainScreen.bounds)
        val (width, height) = UIScreen.mainScreen.bounds.useContents { size.width.toInt() to size.height.toInt() }
        val content = @Composable { Root(width, height) }
        // Compose draws through Metal; without it (a macOS VM has no GPU) it draws on the CPU instead.
        window.rootViewController = if (MTLCreateSystemDefaultDevice() != null) ComposeUIViewController { content() } else CpuComposeController(content)
        window.makeKeyAndVisible()
        keptWindow = window
        return true
    }
}

/** The app as on Android: the theme from the settings, the view model, the root. */
@Composable
private fun Root(widthDp: Int, heightDp: Int) {
    val container = OrcaHandyApplication.instance.container
    val appearance by container.settings.appearanceSettings.collectAsState()
    val viewModel = remember { PrintersViewModel(container) }
    CompositionLocalProvider(LocalConfiguration provides Configuration(widthDp, heightDp)) {
        OrcaTheme(appearance) { IosOrcaHandyApp(viewModel) }
    }
}

/**
 * For testing in the simulator without typing: `-addPrinterHost <ip> -addPrinterSerial <serial> -addPrinterCode <code>
 * [-addPrinterName <name>]` as launch arguments (NSUserDefaults' argument domain, never written) adds that printer
 * through the same probe the setup screen uses, if it isn't there yet.
 */
private object TestLaunch {
    /** With -reportTo: a few facts a test run can't see on screen (the Keychain sealer, Metal, the printers). */
    fun selfTest() {
        if (IosTesting.reportTo == null) return
        GlobalScope.launch(Dispatchers.IO) { runSelfTest() }
    }

    private fun runSelfTest() {
        val lines = ArrayList<String>()
        lines += "metal: ${MTLCreateSystemDefaultDevice() != null}"
        val sealer = dev.skye.orcahandy.app.KeystoreSealer("orcahandy_selftest_v1")
        val sealed = runCatching { sealer.seal("selftest".encodeToByteArray()) }
        lines += "sealer: " + sealed.fold(
            { s -> (if (s.startsWith("ks1:")) "keychain" else "fallback ${s.take(4)}") + ", reopens: " + runCatching { sealer.open(s).decodeToString() == "selftest" }.getOrElse { "no: ${it.message}" } },
            { "failed: ${it.message}" },
        )
        lines += "printers: " + OrcaHandyApplication.instance.container.lanPrinters().joinToString { "${it.name} ${it.host} pinned=${it.certificateSha256 != null}" }
        IosTesting.upload("selftest.txt", lines.joinToString("\n").encodeToByteArray())
    }

    fun addPrinterIfAsked() {
        val defaults = NSUserDefaults.standardUserDefaults
        val host = defaults.stringForKey("addPrinterHost") ?: return
        val serial = defaults.stringForKey("addPrinterSerial") ?: return
        val code = defaults.stringForKey("addPrinterCode") ?: return
        val name = defaults.stringForKey("addPrinterName") ?: "Test printer"
        val container = OrcaHandyApplication.instance.container
        if (container.lanPrinters().any { it.serial.equals(serial, ignoreCase = true) && it.host == host }) return
        GlobalScope.launch(Dispatchers.IO) {
            val form = LanPrinterForm(name, host, serial, code).normalized()
            runCatching { LanPrinterProbe.probe(form) }
                .onSuccess { found ->
                    container.savePrinter(
                        LanPrinterConfig("lan-test-" + form.serial.takeLast(6), form.name, form.host, form.serial, form.accessCode, found.certificateSha256),
                    )
                    container.repository.refresh()
                    UiMessages.post("$name added")
                }
                .onFailure { UiMessages.post("Couldn't add $name: ${it.message}") }
        }
    }
}
