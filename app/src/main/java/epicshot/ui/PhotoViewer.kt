package epicshot.ui

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import epicshot.core.log.Outcome
import epicshot.photos.Kind
import epicshot.photos.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** One of the pictures of a trigger. */
data class ShotKey(val id: Long, val kind: Kind)

/** All [keys] one after the other, to look at closely, choose and rate. */
@Composable
fun PhotoViewer(
    keys: List<ShotKey>, first: ShotKey, photos: List<Photo>, selected: Set<ShotKey>,
    onSelect: (ShotKey) -> Unit, onRate: (Photo, Int) -> Unit, onSave: () -> Unit, onClose: () -> Unit,
) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val pages = rememberPagerState(keys.indexOf(first).coerceAtLeast(0)) { keys.size }
    var zoomed by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding()) {
            val key = keys[pages.currentPage]
            val photo = photos.firstOrNull { it.id == key.id }
            val shot = photo?.shots?.firstOrNull { it.kind == key.kind }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClose) { Text("✕ Close", color = Color.White) }
                Text(
                    "${pages.currentPage + 1} of ${keys.size}  ·  " + when {
                        shot == null -> "deleted"
                        shot.full == null -> "small picture only"
                        key.kind == Kind.DECIDED -> "when decided"
                        photo.result == Outcome.WOULD_TRIGGER -> "when the Sony would fire"
                        else -> "when the Sony fired"
                    } + if (photo?.saved?.containsKey(key.kind) == true) "  ·  ✓ in the gallery" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalPager(pages, Modifier.weight(1f).fillMaxWidth().clipToBounds(), userScrollEnabled = !zoomed, key = { keys[it].toString() }) { page ->
                val here = keys[page]
                Zoomable(photos.firstOrNull { it.id == here.id }?.shots?.firstOrNull { it.kind == here.kind }?.best, page == pages.currentPage) { zoomed = it }
            }
            if (photo != null && shot != null) Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 4.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                FilterChip(key in selected, { onSelect(key) }, { Text(if (key in selected) "✓ Selected" else "Select") })
                FilterChip(photo.rating > 0, { onRate(photo, if (photo.rating > 0) 0 else 1) }, { Text("👍") })
                FilterChip(photo.rating < 0, { onRate(photo, if (photo.rating < 0) 0 else -1) }, { Text("👎") })
                if (selected.isNotEmpty()) TextButton(onSave) { Text("Save ${selected.size}") }
            }
        }
    }
}

/** Two fingers zoom, one finger moves the enlarged picture, a double tap goes in and out. */
@Composable
private fun Zoomable(file: File?, current: Boolean, onZoom: (Boolean) -> Unit) {
    val image by produceState<ImageBitmap?>(null, file) { value = file?.let { withContext(Dispatchers.IO) { largePicture(it) } } }
    var scale by remember(file) { mutableFloatStateOf(1f) }
    var move by remember(file) { mutableStateOf(Offset.Zero) }
    fun change(area: IntSize, zoom: Float, at: Offset, by: Offset) {
        val new = (scale * zoom).coerceIn(1f, MAX_ZOOM)
        // What is under the fingers stays there.
        val middle = Offset(area.width / 2f, area.height / 2f)
        val moved = (move - (at - middle)) * (new / scale) + (at - middle) + by
        val x = area.width * (new - 1) / 2
        val y = area.height * (new - 1) / 2
        scale = new
        move = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
        if (current) onZoom(new > 1f)
    }
    if (!current && scale != 1f) { scale = 1f; move = Offset.Zero }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(file) { detectTapGestures(onDoubleTap = { change(size, if (scale > 1f) 1 / scale else 3f, it, Offset.Zero) }) }
            .pointerInput(file) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        // One finger on a picture that is not enlarged turns the page.
                        if (fingers > 1 || fingers == 1 && scale > 1f) {
                            change(size, event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it != Offset.Unspecified } ?: Offset.Zero, event.calculatePan())
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        Alignment.Center,
    ) {
        val shown = image
        if (shown == null) { if (file != null) CircularProgressIndicator() }
        else Image(
            shown, "Photo", Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = move.x; translationY = move.y },
            contentScale = ContentScale.Fit,
        )
    }
}

/** Upright, and not larger than the graphics chip can show. */
private fun largePicture(file: File): ImageBitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        var sample = 1
        while (maxOf(info.size.width, info.size.height) / sample > MAX_SIDE) sample++
        decoder.setTargetSampleSize(sample)
    }.asImageBitmap()
}.getOrNull()

private const val MAX_ZOOM = 10f
private const val MAX_SIDE = 4096
