package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.PhoneMoveStore
import dev.skye.orcahandy.core.PhoneMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MoveStep { CHOOSE, EXPORT_PASSWORD, IMPORT_PASSWORD, WORKING, DONE }

/**
 * Issue #30: Settings > "Back up your settings" (it was "Move to a new phone"). Back up writes one file (wherever the
 * user picks) with the printers, their access codes, the cameras and the settings, encrypted with a password they
 * choose; Restore reads one back, on this phone or a new one. The Bambu account isn't in it.
 *
 * Gives what its row does on a tap. It's remembered by the page, not by the row: the row moves to another column when the
 * phone turns, and a password half typed or a file being written must not go with it.
 */
@Composable
internal fun rememberPhoneMove(): (() -> Unit)? {
    val context = LocalContext.current
    val container = (context.applicationContext as OrcaHandyApplication).container
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<MoveStep?>(null) }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Uri?>(null) }

    fun finish(words: String) {
        password = ""
        again = ""
        message = words
        step = MoveStep.DONE
    }

    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult finish("Not saved.")
        if (password.length < PhoneMove.MIN_PASSWORD) {
            // The app was closed while the file picker was open, and the password with it: no empty file left behind.
            runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
            return@rememberLauncherForActivityResult finish("Password lost while saving. Back up again.")
        }
        val secret = password.toCharArray()
        step = MoveStep.WORKING
        scope.launch {
            val words = withContext(Dispatchers.IO) {
                runCatching {
                    val file = PhoneMoveStore.export(container, secret)
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file) }
                    OrcaLog.i("OrcaMove", "backup: saved to a file the user picked")
                    "Saved. Restore it with the same password."
                }.logFailure("OrcaMove", "backup: saving the file").getOrElse {
                    runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    "Couldn't save it (${it.javaClass.simpleName})."
                }
            }
            secret.fill(' ')
            finish(words)
        }
    }
    val openFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            step = null
            return@rememberLauncherForActivityResult
        }
        picked = uri
        step = MoveStep.IMPORT_PASSWORD
    }

    val open = remember {
        {
            // A password typed into a dialog that was closed is never kept for the next time.
            password = ""
            again = ""
            step = MoveStep.CHOOSE
        }
    }

    when (step) {
        MoveStep.CHOOSE -> AppDialog(
            onDismissRequest = { step = null },
            title = { Text("Back up your settings") },
            text = {
                Text(
                    "Printers with access codes, cameras and settings. Not your Bambu sign-in.",
                )
            },
            confirmButton = { TextButton(onClick = { step = MoveStep.EXPORT_PASSWORD }) { Text("Back up") } },
            dismissButton = { TextButton(onClick = { openFrom.launch(arrayOf("*/*")) }) { Text("Restore") } },
        )
        MoveStep.EXPORT_PASSWORD -> {
            val problem = when {
                password.length < PhoneMove.MIN_PASSWORD -> "At least ${PhoneMove.MIN_PASSWORD} characters."
                again != password -> "The two don't match yet."
                else -> null
            }
            AppDialog(
                onDismissRequest = { step = null },
                title = { Text("Choose a password") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Without it, nobody can open the file.")
                        PasswordField("Password", password) { password = it }
                        PasswordField("The same again", again) { again = it }
                        Text(problem ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { saveTo.launch(PhoneMove.FILE_NAME) }, enabled = problem == null) { Text("Save the file") }
                },
                dismissButton = { TextButton(onClick = { step = null }) { Text("Cancel") } },
            )
        }
        MoveStep.IMPORT_PASSWORD -> AppDialog(
            onDismissRequest = { step = null },
            title = { Text("The file's password") },
            text = { PasswordField("Password", password) { password = it } },
            confirmButton = {
                TextButton(
                    enabled = password.isNotEmpty(),
                    onClick = {
                        val uri = picked ?: return@TextButton
                        val secret = password.toCharArray()
                        step = MoveStep.WORKING
                        scope.launch {
                            val words = withContext(Dispatchers.IO) {
                                runCatching {
                                    // At most a little past the largest export: a big file picked by mistake isn't read whole.
                                    val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
                                        val limit = 4 * 1024 * 1024 + 1
                                        val out = java.io.ByteArrayOutputStream()
                                        val buffer = ByteArray(64 * 1024)
                                        while (out.size() < limit) {
                                            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
                                            if (n < 0) break
                                            out.write(buffer, 0, n)
                                        }
                                        out.toByteArray()
                                    }
                                    PhoneMoveStore.import(container, bytes, secret)
                                }.logFailure("OrcaMove", "restore: reading the file").getOrElse { (it as? PhoneMove.CannotOpen)?.message ?: "Couldn't read it (${it.javaClass.simpleName})." }
                            }
                            secret.fill(' ')
                            container.repository.refresh()
                            finish(words)
                        }
                    },
                ) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { step = null }) { Text("Cancel") } },
        )
        MoveStep.WORKING -> AppDialog(
            onDismissRequest = {},
            title = { Text("Working…") },
            text = { Text("This takes a moment.") },
            confirmButton = {},
        )
        MoveStep.DONE -> AppDialog(
            onDismissRequest = { step = null },
            title = { Text("Back up your settings") },
            text = { Text(message.orEmpty()) },
            confirmButton = { TextButton(onClick = { step = null }) { Text("OK") } },
        )
        null -> Unit
    }
    return open
}

@Composable
private fun PasswordField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}
