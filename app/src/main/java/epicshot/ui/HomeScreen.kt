package epicshot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.decide.Foresight
import epicshot.core.decide.Outlook
import epicshot.core.detect.Signal
import epicshot.core.remote.RemoteStatus
import epicshot.core.status.Fix
import epicshot.core.trigger.Amount
import epicshot.gemma.GemmaState
import epicshot.service.EpicService
import epicshot.service.EpicSession
import epicshot.service.RunState
import epicshot.service.label
import epicshot.settings.EpicConfig
import kotlinx.coroutines.launch

@Composable
private fun Choice(title: String, firstChosen: Boolean, first: String, second: String, hint: String, onChoose: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(firstChosen, { onChoose(true) }, { Text(first) })
                FilterChip(!firstChosen, { onChoose(false) }, { Text(second) })
            }
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun HomeScreen(
    session: EpicSession,
    phone: PhoneState,
    problem: String?,
    modifier: Modifier,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRemote: (Int) -> Unit,
    onFix: (Fix) -> Unit,
    onAllowFiles: () -> Unit,
) {
    val state by session.state.collectAsStateWithLifecycle()
    val remote by session.remote.status.collectAsStateWithLifecycle()
    val config by session.config.collectAsStateWithLifecycle()
    val records by session.log.records.collectAsStateWithLifecycle()
    var testing by remember { mutableStateOf(false) }
    val running = state.run == RunState.RUNNING
    val c = config ?: return
    val paired = phone.paired
    val context = LocalContext.current
    val gemma by session.gemma.collectAsStateWithLifecycle()

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Epic Shot", style = MaterialTheme.typography.headlineMedium)

        StatusCard(session, phone, onFix)

        Button(
            if (running) onStop else onStart,
            Modifier.fillMaxWidth().height(64.dp),
            colors = if (running) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
        ) { Text(if (running) "Stop" else "Start", style = MaterialTheme.typography.titleLarge) }

        if (state.run != RunState.OFF) {
            Text(
                "${state.triggers} " + (if (c.dryRun) "would trigger" else "shots") +
                    if (state.misses > 0) ", ${state.misses} missed" else "",
                style = MaterialTheme.typography.headlineSmall,
            )
            if (running) Text("Analysing ${state.fps} frames per second. You can turn the screen off.")
        }

        listOfNotNull(
            problem,
            state.cameraProblem,
            "Battery is low.".takeIf { state.batteryLow },
            "The phone is hot, so analysis is slowed down.".takeIf { state.thermalStatus >= 2 },
            "The camera reported no focus ${state.focusFailures} times in a row. It may be set to manual focus, or it cannot focus on the scene."
                .takeIf { state.focusFailures >= 2 },
        ).forEach { Text(it, color = MaterialTheme.colorScheme.error) }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sony camera", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (!paired && remote == RemoteStatus.Disconnected) "Not paired yet. A dry run works without it."
                    else remote.label().replaceFirstChar(Char::uppercase)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ onRemote(PAIRING_PAGE) }) { Text(if (paired) "Pairing" else "Pair camera") }
                    if (paired) OutlinedButton({ onRemote(REMOTE_PAGE) }) { Text("Remote") }
                    if (remote is RemoteStatus.Ready) Button(enabled = !testing, onClick = {
                        testing = true
                        session.scope.launch {
                            try { session.fire(0f, emptyMap()) } finally { testing = false }
                        }
                    }) { Text("Test shot") }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Dry run", style = MaterialTheme.typography.titleMedium)
                    Text(if (c.dryRun) "Only logs what would trigger" else "Takes real photos")
                }
                Switch(c.dryRun, { on -> session.scope.launch { session.settings.save(c.copy(dryRun = on)) } })
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Shoots when", style = MaterialTheme.typography.titleMedium)
                val moments = listOf(
                    Signal.FACE to "somebody smiles or laughs", Signal.FUNNY to "somebody makes a funny face",
                    Signal.POSE to "somebody jumps or raises both hands", Signal.PEOPLE to "people hug, or a group smiles at the camera",
                    Signal.PET to "a pet is whole, centred and still", Signal.GEMMA to "Gemma likes the moment",
                ).filter { it.first in c.activeSignals && (it.first != Signal.GEMMA || phone.filesAllowed && phone.gemmaFound) }.map { it.second }
                Text(moments.joinToString(", ").replaceFirstChar(Char::uppercase).ifEmpty { "Every detector is switched off in Settings" } + ".", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Nice pose or view", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !c.nice -> "Off. Turn it on to shoot without a smile, when Gemma likes the pose or the view."
                            Signal.GEMMA !in c.activeSignals -> "Needs Gemma. Turn it on below."
                            else -> "Gemma decides, no smile needed. Your likes on Photos teach it your taste."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(c.nice, { on ->
                    session.scope.launch {
                        // Without Gemma nobody would judge.
                        session.settings.save(c.copy(nice = on, disabled = if (on) c.disabled - Signal.GEMMA else c.disabled))
                    }
                })
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val chosen = Amount.entries.firstOrNull {
                    it.trigger == c.trigger.copy(smoothingMs = it.trigger.smoothingMs, leadMs = it.trigger.leadMs)
                }
                fun seconds(ms: Long) = "${ms / 1000} s"
                Text("How many photos", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Amount.entries.forEach { amount ->
                        FilterChip(chosen == amount, {
                            val t = amount.trigger.copy(smoothingMs = c.trigger.smoothingMs, leadMs = c.trigger.leadMs)
                            session.scope.launch { session.settings.save(c.copy(trigger = t)) }
                        }, { Text(amount.name.lowercase().replaceFirstChar(Char::uppercase)) })
                    }
                }
                Text(
                    (if (chosen == null) "Your own values from Settings. " else "") +
                        "At least ${seconds(c.trigger.cooldownMs)} between photos. " +
                        if (c.trigger.repeatMs == 0L) "One photo per moment."
                        else "A moment that lasts gives another one after ${seconds(maxOf(c.trigger.repeatMs, c.trigger.cooldownMs))}.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val hold = c.fire.holdMs
                fun save(ms: Long) { session.scope.launch { session.settings.save(c.copy(fire = c.fire.copy(holdMs = ms))) } }
                Text("Photos per moment", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(hold == 0L, { save(0) }, { Text("One") })
                    FilterChip(hold == EpicConfig.BURST_MS, { save(EpicConfig.BURST_MS) }, { Text("Burst") })
                    if (hold != 0L && hold != EpicConfig.BURST_MS) FilterChip(true, {}, { Text("Custom, $hold ms") })
                }
                Text("Burst needs the Sony's drive mode set to continuous shooting.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Focus in advance", style = MaterialTheme.typography.titleMedium)
                    Text("Test with your camera", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Keeps the Sony's shutter half pressed while a person or a pet is in the dashed frame, so the photo comes sooner. Uses more of its battery.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(c.focusInAdvance, { on -> session.scope.launch { session.settings.save(c.copy(focusInAdvance = on)) } })
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Fire early", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "The app learns how good moments build up and fires before they are there, as the Sony needs about a second. " + aheadText(state.outlook, c.early),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(c.early, { on -> session.scope.launch { session.settings.save(c.copy(early = on)) } })
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Phone photos in full quality", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "The phone takes its own photos of each moment. Choose the good ones on Photos and save them to your gallery. The newest 100 moments are kept, up to about 1 GB.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(c.phonePhotos, { on -> session.scope.launch { session.settings.save(c.copy(phonePhotos = on)) } })
            }
        }
        Choice(
            "Phone camera", c.frontCamera, "Front", "Back",
            if (running && state.frontCamera != null && state.frontCamera != c.frontCamera) "Not available on this phone, using the other one"
            else "Point it the same way as the Sony",
        ) { front -> session.scope.launch { session.settings.save(c.copy(frontCamera = front)) } }

        val useGemma = Signal.GEMMA in c.activeSignals
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Gemma", style = MaterialTheme.typography.titleMedium)
                        Text(gemmaText(useGemma, phone, gemma))
                    }
                    Switch(useGemma, { on ->
                        session.scope.launch {
                            session.settings.save(c.copy(disabled = if (on) c.disabled - Signal.GEMMA else c.disabled + Signal.GEMMA))
                        }
                    })
                }
                if (useGemma && !phone.filesAllowed) Button(onAllowFiles) { Text("Allow file access") }
                if (useGemma && (gemma as? GemmaState.Failed)?.againInMs == null && gemma is GemmaState.Failed)
                    Button({ EpicService.connectGemma(context) }) { Text("Try again") }
            }
        }

        records.firstOrNull()?.let {
            Text("Last event", style = MaterialTheme.typography.titleMedium)
            RecordRow(it)
        }
        DiagnosticsButtons(session)
    }
}

fun aheadText(outlook: Outlook, on: Boolean): String = when {
    outlook.announced < Foresight.NEEDED ->
        "Still learning, also in a dry run: it foresaw ${outlook.announced} moments of ${Foresight.NEEDED} it needs, and ${outlook.right} came true."
    !outlook.trusted -> "It was right only ${outlook.right} of ${outlook.announced} times, so it waits for the moment as before."
    else -> "It was right ${outlook.right} of the last ${outlook.announced} times" + if (on) ", so it fires early now." else "."
}

private fun gemmaText(on: Boolean, phone: PhoneState, state: GemmaState): String = when {
    !on -> "Off. Only the fast detectors look for moments."
    !phone.filesAllowed -> "Uses the Gemma file in Documents/Shared, like Smart Cam. Android asks for file access once."
    !phone.gemmaFound -> "The Gemma 4 E2B file is not in Documents/Shared, or it is incomplete."
    else -> when (state) {
        is GemmaState.Ready -> "Running on the ${state.backend}. " +
            (state.lastAnswer?.let { "Last answer: $it, after %.1f s".format(state.tookMs / 1000f) } ?: "Waiting for someone in the picture.")
        GemmaState.Loading -> "Loading. This can take a minute, the fast detectors already work."
        is GemmaState.Failed -> "Not working: ${state.reason}. The fast detectors go on." +
            (state.againInMs?.let { " It starts again in ${it / 1000} s." } ?: "")
        else -> "Shared file found. Also looks for good moments while the session runs."
    }
}
