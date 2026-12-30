package epicshot.ui

import android.content.res.Configuration
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.area.onScreen
import epicshot.core.detect.Signal
import epicshot.core.status.Fix
import epicshot.core.trigger.TriggerState
import epicshot.service.EpicService
import epicshot.service.EpicSession
import epicshot.service.RunState
import epicshot.service.Sample

@Composable
fun LiveScreen(session: EpicSession, phone: PhoneState, modifier: Modifier, onFix: (Fix) -> Unit) {
    val state by session.state.collectAsStateWithLifecycle()
    val samples by session.samples.collectAsStateWithLifecycle()
    val config by session.config.collectAsStateWithLifecycle()
    val c = config ?: return

    if (state.run != RunState.RUNNING) {
        Column(modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("Press Start on the Home tab to see the camera and the score here.")
        }
        return
    }

    val scanning by session.area.scanning.collectAsStateWithLifecycle()
    if (scanning) {
        ScanScreen(session, modifier)
        return
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val frame by session.area.frame.collectAsStateWithLifecycle()
        val display = LocalView.current.display?.rotation ?: 0
        val shown = frame.onScreen(mirrored = state.frontCamera != false, quarters = state.turned - display)
        CameraPreview(session, shown, shown)
        val context = LocalContext.current
        Button({ EpicService.want(context) }, Modifier.fillMaxWidth()) { Text("I wanted this") }
        StatusCard(session, phone, onFix)
        AreaCard(session)
        Text(
            "Dashed frame: what the Sony sees. Only this part counts. " + if (state.frontCamera == false) "Back camera." else "Front camera.",
            style = MaterialTheme.typography.bodySmall,
        )
        val last = samples.lastOrNull()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("%.2f".format(last?.decision?.projected ?: 0f), style = MaterialTheme.typography.displaySmall)
            Text(
                when (last?.decision?.state) {
                    TriggerState.WARMUP -> "Settling"
                    TriggerState.ARMED -> "Ready to fire at %.2f".format(c.trigger.highThreshold)
                    TriggerState.COOLDOWN -> "Cooldown"
                    TriggerState.WAITING_FOR_LOW -> "Waiting for the score to fall below %.2f".format(c.trigger.lowThreshold)
                    null -> "Waiting for the camera"
                },
                Modifier.padding(start = 16.dp),
            )
        }
        ScoreGraph(samples, c.trigger.highThreshold, c.trigger.lowThreshold)
        Text(
            state.modelMs?.let { "%d ms per picture, %.1f results per second. Results count for %.1f s.".format(it, state.resultsPerSecond, state.ageLimitMs / 1000f) }
                ?: "Measuring the speed of this phone.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            val chance = state.outlook.chance
            Text("Good moment soon", Modifier.width(130.dp))
            LinearProgressIndicator({ chance ?: 0f }, Modifier.weight(1f))
            Text(if (chance == null) "–" else "%.2f".format(chance), Modifier.padding(start = 8.dp).width(40.dp))
        }
        Text(aheadText(state.outlook, c.early), style = MaterialTheme.typography.bodySmall)
        Text("Sees: " + (last?.seen?.ifEmpty { null } ?: "nobody"))
        c.activeSignals.forEach { signal ->
            val present = last?.signals?.get(signal)
            val value = present ?: 0f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(signal.label(), Modifier.width(130.dp))
                LinearProgressIndicator({ value }, Modifier.weight(1f))
                Text(if (present == null) "none" else "%.2f".format(value), Modifier.padding(start = 8.dp).width(40.dp))
            }
        }
    }
}

/** The frames are in shares of the picture as it lies on the screen, for a screen held upright and sideways. */
@Composable
fun CameraPreview(session: EpicSession, frameUpright: epicshot.core.detect.Box, frameSideways: epicshot.core.detect.Box) {
    val context = LocalContext.current
    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    // The preview is taken off the camera when the screen goes off, the analysis goes on.
    LifecycleStartEffect(view) {
        val provider = view.surfaceProvider
        session.previewSurface.value = provider
        onStopOrDispose { session.previewSurface.compareAndSet(provider, null) }
    }
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f)) {
        AndroidView({ view }, Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            // The 4:3 picture stands upright inside this box while the phone does.
            val picture = if (portrait) Size(size.height * 3 / 4, size.height) else size
            val frame = if (portrait) frameUpright else frameSideways
            drawRect(
                Color.White,
                Offset((size.width - picture.width) / 2 + frame.left * picture.width, (size.height - picture.height) / 2 + frame.top * picture.height),
                Size(frame.width * picture.width, frame.height * picture.height),
                style = Stroke(4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(20f, 12f))),
            )
        }
    }
}

/** The last 30 seconds: smoothed score, both thresholds, and a vertical line per trigger. */
@Composable
private fun ScoreGraph(samples: List<Sample>, high: Float, low: Float) {
    val line = MaterialTheme.colorScheme.primary
    val fire = MaterialTheme.colorScheme.error
    val grid = MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        fun y(v: Float) = size.height * (1 - v.coerceIn(0f, 1f))
        val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 12f))
        listOf(high, low).forEach { drawLine(grid, Offset(0f, y(it)), Offset(size.width, y(it)), 2f, pathEffect = dash) }
        val end = samples.lastOrNull()?.timeMs ?: return@Canvas
        fun x(t: Long) = size.width * (1 - (end - t).toFloat() / EpicSession.GRAPH_MS)
        val path = Path()
        samples.forEachIndexed { i, s ->
            if (i == 0) path.moveTo(x(s.timeMs), y(s.decision.smoothed)) else path.lineTo(x(s.timeMs), y(s.decision.smoothed))
            if (s.decision.fire) drawLine(fire, Offset(x(s.timeMs), 0f), Offset(x(s.timeMs), size.height), 4f)
        }
        drawPath(path, line, style = Stroke(5f))
    }
}

fun Signal.label() = when (this) {
    Signal.FACE -> "Smile or laugh"
    Signal.POSE -> "Jump, hands up"
    Signal.PET -> "Pet position"
    Signal.PEOPLE -> "People together"
    Signal.FUNNY -> "Funny face"
    Signal.GEMMA -> "Gemma"
    Signal.TASTE -> "Your taste"
}
