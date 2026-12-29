package epicshot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.detect.Signal
import epicshot.service.EpicSession
import epicshot.settings.EpicConfig
import epicshot.settings.Mode
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(session: EpicSession, modifier: Modifier) {
    val config by session.config.collectAsStateWithLifecycle()
    val c = config ?: return
    fun save(new: EpicConfig) { session.scope.launch { session.settings.save(new) } }
    val t = c.trigger

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Title("Trigger")
        Setting("Fire at score", t.highThreshold, 0.1f..1f, 0.05f, { "%.2f".format(it) }) {
            save(c.copy(trigger = t.copy(highThreshold = it, lowThreshold = minOf(t.lowThreshold, it - 0.05f))))
        }
        Setting("Ready again below", t.lowThreshold, 0.05f..0.95f, 0.05f, { "%.2f".format(it) }) {
            save(c.copy(trigger = t.copy(lowThreshold = it, highThreshold = maxOf(t.highThreshold, it + 0.05f))))
        }
        Setting("Pause between shots", t.cooldownMs / 1000f, 0.5f..30f, 0.5f, { "%.1f s".format(it) }) {
            save(c.copy(trigger = t.copy(cooldownMs = (it * 1000).toLong())))
        }
        Setting("Another photo while the moment lasts", t.repeatMs / 1000f, 0f..60f, 1f, { if (it == 0f) "never" else "after ${it.toInt()} s" }) {
            save(c.copy(trigger = t.copy(repeatMs = (it * 1000).toLong())))
        }
        Setting("Smoothing", t.smoothingMs.toFloat(), 0f..1000f, 50f, { "${it.toInt()} ms" }) {
            save(c.copy(trigger = t.copy(smoothingMs = it.toLong())))
        }
        Setting("Fire ahead by (delay compensation)", t.leadMs.toFloat(), 0f..1000f, 50f, { "${it.toInt()} ms" }) {
            save(c.copy(trigger = t.copy(leadMs = it.toLong())))
        }

        Title("Detectors")
        val custom = c.mode == Mode.CUSTOM
        if (!custom) Text("People and pets: each of these can fire alone. Choose Custom mix on Home to weigh all detectors.")
        Signal.entries.filter { custom || it in EpicConfig.PEOPLE_AND_PETS_SIGNALS || it == Signal.TASTE && c.nice }.forEach { signal ->
            val on = signal !in c.disabled
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(signal.label() + if (signal == Signal.FUNNY) " (experimental)" else "", Modifier.weight(1f))
                Switch(on, { save(c.copy(disabled = if (it) c.disabled - signal else c.disabled + signal)) })
            }
            if (on && custom) Setting("Weight", c.weights[signal] ?: 0f, 0f..1f, 0.05f, { "%.2f".format(it) }) {
                save(c.copy(weights = c.weights + (signal to it)))
            }
        }
        if (custom) Text(
            "Subject in view means a person, an animal or a ball. Smile, pose and subject are left out of the score while nobody is in view.",
            style = MaterialTheme.typography.bodySmall,
        )
        Setting("Frames per second", c.fps.toFloat(), 2f..20f, 1f, { "${it.toInt()}" }) { save(c.copy(fps = it.toInt())) }

        Title("Sony camera")
        Setting("Sony sees this much of the phone picture", c.sonyView, 0.2f..1f, 0.05f, { "${(it * 100).roundToInt()} %" }) {
            save(c.copy(sonyView = it))
        }
        Text(
            "Compare Live with the Sony's screen and adjust until the dashed frame shows the same part. Smiles and pets outside it do not count.",
            style = MaterialTheme.typography.bodySmall,
        )
        Setting("Give up without focus after", c.fire.focusTimeoutMs / 1000f, 0.5f..6f, 0.5f, { "%.1f s".format(it) }) {
            save(c.copy(fire = c.fire.copy(focusTimeoutMs = (it * 1000).toLong())))
        }
        Setting("Hold the shutter for", c.fire.holdMs.toFloat(), 0f..1000f, 50f, { "${it.toInt()} ms" }) {
            save(c.copy(fire = c.fire.copy(holdMs = it.toLong())))
        }
        Text(
            "Raise the hold time if the camera focuses but takes no photo. In burst mode a longer hold takes more photos.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton({ save(EpicConfig(dryRun = c.dryRun, mode = c.mode, frontCamera = c.frontCamera, sonyView = c.sonyView, nice = c.nice)) }, Modifier.padding(top = 16.dp)) { Text("Restore defaults") }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)

@Composable
private fun Setting(
    name: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float,
    format: (Float) -> String, onChange: (Float) -> Unit,
) {
    var shown by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(vertical = 4.dp)) {
        Row {
            Text(name, Modifier.weight(1f))
            Text(format(shown))
        }
        Slider(
            shown,
            { shown = ((it / step).roundToInt() * step).coerceIn(range) },
            valueRange = range,
            onValueChangeFinished = { onChange(shown) },
        )
    }
}
