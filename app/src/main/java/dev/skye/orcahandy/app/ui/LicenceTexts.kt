package dev.skye.orcahandy.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The licence texts in assets/licences, written by tools/make_licences.py: what the button says, and its file. */
internal object LicenceTexts {
    val all: List<Pair<String, String>> = listOf(
        "GPL-3.0" to "GPL-3.0.txt", "AGPL-3.0" to "AGPL-3.0.txt", "GPL-2.0" to "GPL-2.0.txt",
        "LGPL-2.1" to "LGPL-2.1.txt", "LGPL-3.0" to "LGPL-3.0.txt", "Apache-2.0" to "Apache-2.0.txt", "MPL-2.0" to "MPL-2.0.txt",
        "Others" to "others.txt", "Google's parts" to "ml-kit.txt",
    )

    fun read(context: Context, file: String): List<String> =
        context.assets.open("licences/$file").bufferedReader().use { paragraphs(it.readText()) }

    /**
     * The texts are wrapped by hand at about 75 letters, which breaks badly on a phone: each paragraph becomes one line
     * again, except where a line starts something of its own (a copyright, a list's next point) or was short on purpose.
     */
    fun paragraphs(text: String): List<String> = text.split(Regex("\\n[ \\t]*\\n+")).mapNotNull { block ->
        val lines = block.lines().map(String::trim).filter(String::isNotEmpty)
        if (lines.isEmpty()) return@mapNotNull null
        buildString {
            lines.forEachIndexed { i, line ->
                if (i > 0) append(if (ownLine.containsMatchIn(line) || lines[i - 1].length < SHORT) '\n' else ' ')
                append(line)
            }
        }
    }

    private val ownLine = Regex("^(Copyright|\\(c\\)|©|[-*•]|\\d+[.)] |\\([a-z0-9]\\) )", RegexOption.IGNORE_CASE)
    private const val SHORT = 48
}

/** Help and about, "What it's built with": the parts, whose they are, and each licence's own text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LicenceParts() {
    HelpPoint("The slicer", "OrcaSlicer 2.5.3's engine and presets, AGPL-3.0, with Boost, CGAL, Open CASCADE, OpenCV and others.")
    HelpPoint("The emulator", "QEMU 11.1.4, GPL-2.0, with GLib. It runs Ubuntu 24.04's C libraries, LGPL-2.1 and GPL-3.0.")
    HelpPoint("The app", "AndroidX, Compose, Kotlin, OkHttp and ZXing, Apache-2.0. WebRTC, BSD.")
    HelpPoint("Google ML Kit", "Reads spool labels, on the phone. Google's own terms, not free software.")
    HelpPoint("Source code", "On OrcaHandy's GitHub page, with each release.")
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((name, file) in LicenceTexts.all) TextButton(onClick = { shown = file }) { Text(name) }
    }
    shown?.let { file ->
        val context = LocalContext.current
        val text by produceState(emptyList<String>(), file) { value = withContext(Dispatchers.IO) { LicenceTexts.read(context, file) } }
        AppDialog(
            onDismissRequest = { shown = null },
            title = { Text(LicenceTexts.all.first { it.second == file }.first) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(text) { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { shown = null }) { Text("Close") } },
        )
    }
}
