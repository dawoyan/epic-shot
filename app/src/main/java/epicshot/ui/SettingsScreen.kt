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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.detect.Signal
import epicshot.service.EpicSession
import epicshot.settings.EpicConfig
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(session: EpicSession, modifier: Modifier) {
    val config by session.config.collectAsStateWithLifecycle()
    val c = config ?: return
    fun save(new: EpicConfig) { session.scope.launch { session.settings.save(new) } }
    val t = c.trigger

    var advanced by rememberSaveable { mutableStateOf(false) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Title("Trigger")
        Setting("Fire at score", t.highThreshold, 0.1f..1f, 0.05f, { "%.2f".format(it) }) {
            save(c.copy(trigger = t.copy(highThreshold = it, lowThreshold = minOf(t.lowThreshold, it - 0.05f))))
        }
        Setting("Pause between shots", t.cooldownMs / 1000f, 0.5f..30f, 0.5f, { "%.1f s".format(it) }) {
            save(c.copy(trigger = t.copy(cooldownMs = (it * 1000).toLong())))
        }
        Setting("Another photo while the moment lasts", t.repeatMs / 1000f, 0f..60f, 1f, { if (it == 0f) "never" else "after ${it.toInt()} s" }) {
            save(c.copy(trigger = t.copy(repeatMs = (it * 1000).toLong())))
        }

        Title("Detectors")
        Text("Each of these can fire alone.")
        Signal.entries.filter { it != Signal.TASTE || c.nice }.forEach { signal ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(signal.label() + if (signal == Signal.FUNNY) " (experimental)" else "", Modifier.weight(1f))
                Switch(signal !in c.disabled, { save(c.copy(disabled = if (it) c.disabled - signal else c.disabled + signal)) })
            }
        }

        Title("Sony camera")
        val screen by session.area.screen.collectAsStateWithLifecycle()
        if (screen != null) Text("The dashed frame comes from your scan of the Sony's screen. To set it by hand, press Use whole picture on Live first.")
        else Setting("Sony sees this much of the phone picture", c.sonyView, 0.2f..1f, 0.05f, { "${(it * 100).roundToInt()} %" }) {
            save(c.copy(sonyView = it))
        }
        Text(
            "Smiles and pets outside the dashed frame do not count. Compare Live with the Sony's screen, or scan that screen on Live.",
            style = MaterialTheme.typography.bodySmall,
        )
        Setting("Hold the shutter for", c.fire.holdMs.toFloat(), 0f..1000f, 50f, { "${it.toInt()} ms" }) {
            save(c.copy(fire = c.fire.copy(holdMs = it.toLong())))
        }
        Text(
            "One on Home is 0 ms and Burst is ${EpicConfig.BURST_MS} ms. Raise it if the camera focuses but takes no photo. With continuous shooting, a longer hold takes more photos.",
            style = MaterialTheme.typography.bodySmall,
        )

        TextButton({ advanced = !advanced }, Modifier.padding(top = 16.dp)) { Text(if (advanced) "▾ Advanced" else "▸ Advanced") }
        if (advanced) {
            Setting("Smoothing", t.smoothingMs.toFloat(), 0f..1000f, 50f, { "${it.toInt()} ms" }) {
                save(c.copy(trigger = t.copy(smoothingMs = it.toLong())))
            }
            Setting("Fire ahead by (delay compensation)", t.leadMs.toFloat(), 0f..1000f, 50f, { "${it.toInt()} ms" }) {
                save(c.copy(trigger = t.copy(leadMs = it.toLong())))
            }
            Setting("Ready again below", t.lowThreshold, 0.05f..0.95f, 0.05f, { "%.2f".format(it) }) {
                save(c.copy(trigger = t.copy(lowThreshold = it, highThreshold = maxOf(t.highThreshold, it + 0.05f))))
            }
            Setting("Frames per second", c.fps.toFloat(), 2f..20f, 1f, { "${it.toInt()}" }) { save(c.copy(fps = it.toInt())) }
            Setting("Give up without focus after", c.fire.focusTimeoutMs / 1000f, 0.5f..6f, 0.5f, { "%.1f s".format(it) }) {
                save(c.copy(fire = c.fire.copy(focusTimeoutMs = (it * 1000).toLong())))
            }
        }
        OutlinedButton({ save(EpicConfig(dryRun = c.dryRun, frontCamera = c.frontCamera, sonyView = c.sonyView, nice = c.nice)) }, Modifier.padding(top = 16.dp)) { Text("Restore defaults") }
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
