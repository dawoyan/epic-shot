package epicshot.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.area.SonyArea
import epicshot.core.area.AreaState
import epicshot.core.detect.Box as Area
import epicshot.service.EpicSession
import epicshot.vision.upright
import kotlin.math.hypot

/** On Live: what sets the dashed frame, and how to change it. */
@Composable
fun AreaCard(session: EpicSession) {
    val state by session.state.collectAsStateWithLifecycle()
    val screen by session.area.screen.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("What the Sony sees", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                screen?.let { Image(it.asImageBitmap(), "Your picture of the Sony's screen", Modifier.width(96.dp)) }
                Text(
                    when {
                        screen == null -> "The dashed frame is set by hand in Settings. Or take a picture of the Sony's screen, and Epic Shot finds that area by itself."
                        state.area == AreaState.FOUND -> "Found. The dashed frame shows it. Scan again if you move or zoom the Sony."
                        state.area == AreaState.WHOLE -> "Not found in the phone's view, so the whole picture counts. Check that both look the same way, or scan again. It keeps looking."
                        else -> "Put the phone in its place beside the Sony, looking the same way. Looking for the area now."
                    },
                    Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ session.area.scanning.value = true }) { Text(if (screen == null) "Scan the Sony's screen" else "Scan again") }
                if (screen != null) OutlinedButton({
                    session.area.forget()
                    session.useWholePicture()
                }) { Text("Use whole picture") }
            }
        }
    }
}

/** Where the Sony's 3:2 picture should be while it is photographed. */
private fun guide(width: Float, height: Float): Area {
    val w = minOf(width, height * 1.5f) * 0.85f
    val x = w / width / 2
    val y = w / 1.5f / height / 2
    return Area(0.5f - x, 0.5f - y, 0.5f + x, 0.5f + y)
}

@Composable
fun ScanScreen(session: EpicSession, modifier: Modifier) {
    val area = session.area
    val taken by area.taken.collectAsStateWithLifecycle()
    val activity = LocalContext.current as? Activity
    // No photos are taken while scanning, so it must not stay on unnoticed.
    LifecycleStartEffect(Unit) { onStopOrDispose { if (activity?.isChangingConfigurations != true) area.endScan() } }
    var missing by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val photo = taken
        if (photo == null) {
            Text("Scan the Sony's screen", style = MaterialTheme.typography.titleLarge)
            Text("Leave the Sony in its place, switched on and showing the scene. Hold the back of the phone in front of its screen, straight, until the picture fills the dashed frame. The viewfinder works too, but it is harder to hit.")
            CameraPreview(session, guide(3f, 4f), guide(4f, 3f))
            Text("No photos are taken while you scan.", style = MaterialTheme.typography.bodySmall)
            if (missing) Text("No picture from the phone camera yet. Try again in a moment.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val picture = area.phonePicture()?.bitmap
                    missing = picture == null
                    area.taken.value = picture
                }) { Text("Take") }
                OutlinedButton(area::endScan) { Text("Cancel") }
            }
        } else Corners(photo, area)
    }
}

@Composable
private fun Corners(photo: Bitmap, area: SonyArea) {
    var corners by remember(photo) {
        val g = guide(photo.width.toFloat(), photo.height.toFloat())
        mutableStateOf(listOf(g.left to g.top, g.right to g.top, g.right to g.bottom, g.left to g.bottom))
    }
    Text("Mark the picture", style = MaterialTheme.typography.titleLarge)
    Text("Drag the four corners to the corners of the picture on the Sony's screen. Leave out the black border and the camera itself.")
    val color = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().aspectRatio(photo.width.toFloat() / photo.height)) {
        Image(remember(photo) { photo.asImageBitmap() }, "Taken picture", Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().pointerInput(photo) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume() // Or the page would scroll
                val held = corners.indices.minBy {
                    hypot(corners[it].first * size.width - down.position.x, corners[it].second * size.height - down.position.y)
                }
                // The finger can stay beside the corner, so that it does not hide it.
                val beside = Offset(corners[held].first * size.width, corners[held].second * size.height) - down.position
                drag(down.id) { change ->
                    change.consume()
                    val to = change.position + beside
                    corners = corners.mapIndexed { i, old ->
                        if (i == held) (to.x / size.width).coerceIn(0f, 1f) to (to.y / size.height).coerceIn(0f, 1f) else old
                    }
                }
            }
        }) {
            val points = corners.map { Offset(it.first * size.width, it.second * size.height) }
            points.forEachIndexed { i, p ->
                drawLine(color, p, points[(i + 1) % 4], 5f)
                drawCircle(Color.White, 26f, p, style = Stroke(9f))
                drawCircle(color, 26f, p, style = Stroke(5f))
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ area.use(SonyArea.straighten(photo, corners)) }) { Text("Use this") }
        OutlinedButton({ area.taken.value = photo.upright(90) }) { Text("Turn") }
        OutlinedButton({ area.taken.value = null }) { Text("Take again") }
    }
    OutlinedButton(area::endScan) { Text("Cancel") }
}
