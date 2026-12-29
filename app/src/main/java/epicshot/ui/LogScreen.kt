package epicshot.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.log.medianShutterMs
import epicshot.service.EpicSession
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LogScreen(session: EpicSession, modifier: Modifier) {
    val records by session.log.records.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var askClear by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) session.scope.launch {
            val message = runCatching { session.log.export(uri) }.fold({ "Log exported" }, { "Export failed: ${it.message}" })
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    Column(modifier.fillMaxSize().padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ export.launch("epic-shot-log.csv") }, enabled = records.isNotEmpty()) { Text("Export CSV") }
            OutlinedButton({ askClear = true }, enabled = records.isNotEmpty()) { Text("Clear") }
        }
        DiagnosticsButtons(session)
        if (records.isEmpty()) Text("No triggers yet.", Modifier.padding(top = 24.dp))
        val medians = listOf(false to "without focus in advance", true to "with focus in advance")
            .mapNotNull { (held, name) -> medianShutterMs(records, held)?.let { "$it ms $name" } }
        if (medians.isNotEmpty()) Text(
            "Usual time from the command to the shutter: ${medians.joinToString()}.",
            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
        )
        LazyColumn { items(records) { RecordRow(it); HorizontalDivider() } }
    }
    if (askClear) AlertDialog(
        onDismissRequest = { askClear = false },
        text = { Text("Delete the whole trigger log?") },
        confirmButton = { TextButton({ askClear = false; session.scope.launch { session.log.clear() } }) { Text("Delete") } },
        dismissButton = { TextButton({ askClear = false }) { Text("Cancel") } },
    )
}

private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm:ss")

@Composable
fun RecordRow(record: TriggerRecord) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            "${TIME.format(Instant.ofEpochMilli(record.epochMs).atZone(ZoneId.systemDefault()))}  ${record.outcome.label()}",
            style = MaterialTheme.typography.titleSmall,
            color = if (record.outcome in GOOD) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        )
        val details = listOfNotNull(
            if (record.parts.isEmpty() && record.removedParts.isEmpty()) "Test shot" else "Score %.2f".format(record.score),
            record.firedBy.joinToString { it.label() }.ifEmpty { null },
            record.focusMs?.let { "focus $it ms" },
            record.focusHeldMs?.let { "focus held %.1f s before".format(it / 1000f) },
            record.shutterMs?.let { "shutter $it ms" },
        )
        Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
}

private val GOOD = setOf(Outcome.SHOT, Outcome.WOULD_TRIGGER)

private fun Outcome.label() = when (this) {
    Outcome.WOULD_TRIGGER -> "Would trigger"
    Outcome.SHOT -> "Shot"
    Outcome.NO_FOCUS -> "No focus reported"
    Outcome.NO_SHUTTER -> "Focused, but no shot reported"
    Outcome.NOT_CONNECTED -> "Camera not connected"
    Outcome.CONNECTION_LOST -> "Connection lost"
    Outcome.BUSY -> "Camera still busy"
}
