package epicshot.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.area.AreaState
import epicshot.core.status.Fix
import epicshot.core.status.blockers
import epicshot.core.status.momentText
import epicshot.diag.Diagnostics
import epicshot.service.EpicSession
import epicshot.service.RunState
import kotlinx.coroutines.launch

/** Says whether real photos will be taken, and if not, why, with a button that fixes it. */
@Composable
fun StatusCard(session: EpicSession, phone: PhoneState, onFix: (Fix) -> Unit) {
    val state by session.state.collectAsStateWithLifecycle()
    val remote by session.remote.status.collectAsStateWithLifecycle()
    val config by session.config.collectAsStateWithLifecycle()
    val records by session.log.records.collectAsStateWithLifecycle()
    val samples by session.samples.collectAsStateWithLifecycle()
    val c = config ?: return
    val running = state.run == RunState.RUNNING
    val blockers = blockers(c.dryRun, phone.bluetoothAllowed, phone.paired, remote, records.firstOrNull()?.outcome, running && state.tooSlow, running && state.area == AreaState.SEARCHING)
    val good = blockers.isEmpty()

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                when {
                    !good -> "Why no photo is taken"
                    running -> "Taking real photos"
                    else -> "Ready. Press Start"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            blockers.forEach { blocker ->
                Text(blocker.text)
                blocker.fix?.let { fix ->
                    Button({ onFix(fix) }) {
                        Text(
                            when (fix) {
                                Fix.REAL_PHOTOS -> "Take real photos"
                                Fix.ALLOW_BLUETOOTH -> "Allow Bluetooth"
                                Fix.PAIR -> "Pair camera"
                            }
                        )
                    }
                }
            }
            if (running && !state.scanning && state.area != AreaState.SEARCHING) {
                val last = samples.lastOrNull()
                val strongest = last?.signals?.filterKeys { it in c.activeSignals }?.maxByOrNull { it.value }?.key
                Text("Now: " + momentText(last?.decision, c.trigger, strongest?.label(), last?.facesOutside ?: 0, last?.seen.orEmpty()))
            }
        }
    }
}

@Composable
fun DiagnosticsButtons(session: EpicSession) {
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    fun run(block: suspend () -> Unit) {
        busy = true
        session.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                Toast.makeText(context, "Diagnostics failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ run { Diagnostics.share(context, session) } }, enabled = !busy) { Text("Send diagnostics") }
            OutlinedButton({
                run {
                    // The clipboard has a size limit, and the newest lines matter most.
                    val text = Diagnostics.report(context, session)
                    val short = if (text.length > 60_000) text.take(12_000) + "\n[...]\n" + text.takeLast(48_000) else text
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Epic Shot diagnostics", short))
                    Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
                }
            }, enabled = !busy) { Text("Copy") }
        }
        Text("A text file with scores, settings and errors. No pictures.", style = MaterialTheme.typography.bodySmall)
    }
}
