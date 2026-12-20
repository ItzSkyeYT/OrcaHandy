package dev.skye.orcahandy.app.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.skye.orcahandy.app.AmsPictures
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Draws screens as on a phone: 411 × 891 dp, the status bar's and the camera hole's room kept free. */
object Look {
    private const val PX = 2

    enum class Shape(val qualifiers: String, val insets: (WindowInsetsCompat.Builder) -> Unit) {
        LAND("w891dp-h411dp-long-notround-land-night-xhdpi", { b ->
            b.setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24 * PX, 0, 0))
            b.setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 16 * PX))
            b.setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(29 * PX, 0, 0, 0))
        }),
        PORT("w411dp-h891dp-long-notround-port-night-xhdpi", { b ->
            b.setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 29 * PX, 0, 0))
            b.setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 16 * PX))
            b.setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, 29 * PX, 0, 0))
        }),
        TABLET("w1280dp-h800dp-xlarge-notlong-notround-land-night-xhdpi", { b ->
            b.setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24 * PX, 0, 0))
            b.setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 24 * PX))
        }),
    }

    /** -Porcahandy.look.shapes=tablet draws those instead. */
    private val asked = System.getProperty("look.shapes", "land,port").split(',').map { Shape.valueOf(it.uppercase()) }
    private val only = System.getProperty("look.only").orEmpty().split(',').filter { it.isNotBlank() }

    /** [content] in both shapes to build/look/[name]-land.png and -port.png; a screen that can't be drawn is said, not fatal. */
    fun at(name: String, tab: AppTab? = null, shapes: List<Shape> = asked, waitMs: Long = 400, content: @Composable () -> Unit) {
        if (only.isNotEmpty() && only.none { it in name }) return
        for (shape in shapes) {
            val file = "build/look/$name-${shape.name.lowercase()}.png"
            try {
                draw(file, shape, tab, waitMs, content)
                println("LOOK ok $file")
            } catch (e: Throwable) {
                println("LOOK failed $file: ${generateSequence(e) { it.cause }.last().let { "${it.javaClass.simpleName} ${it.message?.take(200)} at ${it.stackTrace.firstOrNull { f -> "skye" in f.className }}" }}")
            }
        }
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun draw(file: String, shape: Shape, tab: AppTab?, waitMs: Long, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(shape.qualifiers)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        val activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        try {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            activity.setContent {
                OrcaTheme(AppearanceSettings(theme = ThemeMode.DARK, materialYou = false, pureBlack = true)) {
                    CompositionLocalProvider(
                        LocalAppSnackbarHost provides SnackbarHostState(), LocalNow provides mutableLongStateOf(NOW),
                        LocalAmsPainter provides AmsPictures(activity),
                        // A pop-up is drawn as it is, not recorded for its way back.
                        LocalInspectionMode provides ("/dialog-" in file),
                    ) {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            if (tab == null) Box(Modifier.fillMaxSize()) { content() }
                            else TabsFrame(tab, visible = true, onSelect = {}) { RoomForTabs(content) }
                        }
                    }
                }
            }
            val insets = WindowInsetsCompat.Builder().also(shape.insets).build()
            val looper = shadowOf(Looper.getMainLooper())
            val until = System.currentTimeMillis() + waitMs
            var frames = 0
            do {
                // The pages that cover the screen are windows of their own.
                android.view.inspector.WindowInspector.getGlobalWindowViews().forEach { ViewCompat.dispatchApplyWindowInsets(it, insets) }
                looper.idleFor(Duration.ofMillis(100))
                Thread.sleep(20)
                // The first one of a run is slow to start: it gets its frames all the same.
            } while (++frames < 20 || System.currentTimeMillis() < until)
            captureScreenRoboImage(file)
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    /** Now, so "30 days" and "today" have something to show. */
    val NOW: Long = System.currentTimeMillis()
}
