package dev.skye.orcahandy.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.log.OrcaLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Issue #21: Pause and Resume on the running print's notification. Sent the way the printer page sends
 * them; the notification shows the new state when the printer reports it. Stop isn't offered there: it
 * ends the print for good, so it stays behind the page's confirmation.
 */
class PrintActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val printerId = intent.getStringExtra(EXTRA_PRINTER_ID) ?: return
        val id = PrinterId(printerId)
        val command = when (intent.action) {
            ACTION_PAUSE -> PrinterCommand.Pause(id)
            ACTION_RESUME -> PrinterCommand.Resume(id)
            else -> return
        }
        if (command is PrinterCommand.Pause) LocalPauses.note(printerId)
        OrcaLog.i(TAG, "notification button: ${if (command is PrinterCommand.Pause) "pause" else "resume"} tapped")
        val app = context.applicationContext
        val container = (app as OrcaHandyApplication).container
        val pending = goAsync()
        scope.launch {
            try {
                // A receiver has about ten seconds; a slower answer still arrives as the printer's next report.
                val result = withTimeoutOrNull(ANSWER_WITHIN_MS) { container.repository.send(command) }
                if (result == null) OrcaLog.w(TAG, "notification button: no answer in $ANSWER_WITHIN_MS ms, the printer's next report will show it")
                else OrcaLog.i(TAG, "notification button: ${if (result.accepted) "accepted" else "refused"}, confirmed ${result.confirmed}: \"${result.message}\"")
                if (result != null && !result.accepted) {
                    if (command is PrinterCommand.Pause) LocalPauses.clear(printerId)
                    val words = result.message ?: "The printer said no."
                    Handler(Looper.getMainLooper()).post { Toast.makeText(app, words, Toast.LENGTH_LONG).show() }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_PAUSE = "dev.skye.orcahandy.action.PAUSE_PRINT"
        const val ACTION_RESUME = "dev.skye.orcahandy.action.RESUME_PRINT"
        private const val TAG = "OrcaNotify"
        private const val ANSWER_WITHIN_MS = 8_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun intent(context: Context, action: String, printerId: String): Intent =
            Intent(context, PrintActionReceiver::class.java).setAction(action).putExtra(EXTRA_PRINTER_ID, printerId)
    }
}
