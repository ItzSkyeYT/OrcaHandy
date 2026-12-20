package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.AppearanceSettings
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ThemeMode
import dev.skye.orcahandy.app.ui.theme.OrcaTheme
import dev.skye.orcahandy.core.AlertLevel
import dev.skye.orcahandy.core.PrinterAlert
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Report a problem: its page under Settings, its sheet (after a crash, under a printer's error) and the Report button
 * on the printer's alerts, with made-up facts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class ReportLookTest {
    private val ui = ReportUi(
        preview = """
            OrcaHandy 1.1 (6, release)
            samsung SM-A566B, Android 16 (API 36)
            Phone now: Wi-Fi, not metered; battery saver off
            Made 2026-12-17 14:20 +0000

            Settings:
            * = not the default
            * start prints from this phone on
            At default: theme system, Material You on, …
        """.trimIndent(),
        summary = "1 printer · slicer · 1 Cam",
        log = "3 days · 2.4 MB",
        crash = "17 Dec, 09:41",
        fileName = "OrcaHandy-report-2026-12-17-1420.txt",
    )

    @Test
    fun thePage() {
        Look.at("report-screen", tab = AppTab.ME) {
            ReportProblemScreen(ui, words = "", onWords = {}, busy = false, onCopy = {}, onShare = {}, onSave = {}, onBack = {})
        }
        Look.at("report-screen-typed", tab = AppTab.ME, shapes = listOf(Look.Shape.PORT)) {
            ReportProblemScreen(
                ui.copy(crash = null), words = "The print failed at the start: Failed to get AMS mapping table.",
                onWords = {}, busy = false, onCopy = {}, onShare = {}, onSave = {}, onBack = {},
            )
        }
        Look.at("report-screen-light", tab = AppTab.ME, shapes = listOf(Look.Shape.PORT)) {
            OrcaTheme(AppearanceSettings(theme = ThemeMode.LIGHT, materialYou = false)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ReportProblemScreen(ui, words = "", onWords = {}, busy = false, onCopy = {}, onShare = {}, onSave = {}, onBack = {})
                }
            }
        }
    }

    @Test
    fun theSheet() {
        Look.at("report-sheet-crash") {
            OverPage {
                ReportSheetContent("OrcaHandy closed at 09:41", words = "", onWords = {}, busy = false, onCopy = {}, onShare = {}, onSave = {}, onSeeAll = {})
            }
        }
        Look.at("report-sheet-printer", shapes = listOf(Look.Shape.PORT)) {
            OverPage {
                ReportSheetContent(
                    "HMS 0700_2000_0002_0001", words = "Started from Files, plate 2.", onWords = {}, busy = false,
                    onCopy = {}, onShare = {}, onSave = {}, onSeeAll = {},
                )
            }
        }
    }

    @Test
    fun theAlertsCardsReportButton() {
        Look.at("report-alerts-card", shapes = listOf(Look.Shape.PORT)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
                PrinterAlertsCard(
                    listOf(PrinterAlert("0700_2000_0002_0001", AlertLevel.SERIOUS), PrinterAlert("0C00_0300_0002_0001", AlertLevel.COMMON)),
                )
            }
        }
    }

    /** A sheet over a page, as the app's sheet lies (Material's own needs a window Robolectric doesn't draw). */
    @Composable
    private fun OverPage(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            ReportProblemScreen(ui, words = "", onWords = {}, busy = false, onCopy = {}, onShare = {}, onSave = {}, onBack = {})
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)))
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth(),
            ) {
                Column(Modifier.navigationBarsPadding()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
                    }
                    content()
                }
            }
        }
    }
}
