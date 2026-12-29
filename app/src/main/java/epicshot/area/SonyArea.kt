package epicshot.area

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import epicshot.core.area.Gray
import epicshot.core.detect.Box
import epicshot.vision.toJpeg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.hypot
import kotlin.math.roundToInt

class PhonePicture(val timeMs: Long, val bitmap: Bitmap)

/** The user's picture of the Sony's screen, and the part of the phone's picture that counts now. */
class SonyArea(context: Context, private val scope: CoroutineScope) {
    private val file = File(context.noBackupFilesDir, "sony-screen.jpg")

    private val _screen = MutableStateFlow<Bitmap?>(null)
    /** What the Sony's screen showed. Null when the frame is set by hand. */
    val screen = _screen.asStateFlow()

    /** The back camera is open to take that picture. */
    val scanning = MutableStateFlow(false)
    /** Taken, but its corners are not set yet. */
    val taken = MutableStateFlow<Bitmap?>(null)
    val frame = MutableStateFlow(Box.centered(1f))

    /** The newest upright picture of the running session. */
    @Volatile var phonePicture: () -> PhonePicture? = { null }

    init {
        scope.launch(Dispatchers.IO) { if (file.exists()) _screen.compareAndSet(null, BitmapFactory.decodeFile(file.path)) }
    }

    fun use(screen: Bitmap) {
        _screen.value = screen
        endScan()
        scope.launch(Dispatchers.IO) { file.writeBytes(screen.toJpeg(SIZE, 92)) }
    }

    fun forget() {
        _screen.value = null
        scope.launch(Dispatchers.IO) { file.delete() }
    }

    fun endScan() {
        taken.value = null
        scanning.value = false
    }

    companion object {
        const val SIZE = 480

        /** Cuts out the four-sided area and makes it straight. [corners] in shares: top left, top right, bottom right, bottom left. */
        fun straighten(photo: Bitmap, corners: List<Pair<Float, Float>>): Bitmap {
            val p = corners.map { (x, y) -> x * photo.width to y * photo.height }
            fun side(a: Int, b: Int) = hypot(p[a].first - p[b].first, p[a].second - p[b].second)
            val w = (side(0, 1) + side(3, 2)) / 2
            val h = (side(0, 3) + side(1, 2)) / 2
            val scale = SIZE / maxOf(w, h, 1f)
            val width = (w * scale).roundToInt().coerceAtLeast(16)
            val height = (h * scale).roundToInt().coerceAtLeast(16)
            val matrix = Matrix().apply {
                setPolyToPoly(
                    p.flatMap { listOf(it.first, it.second) }.toFloatArray(), 0,
                    floatArrayOf(0f, 0f, width.toFloat(), 0f, width.toFloat(), height.toFloat(), 0f, height.toFloat()), 0, 4,
                )
            }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(photo, matrix, Paint(Paint.FILTER_BITMAP_FLAG)) }
        }
    }
}

fun Bitmap.toGray(width: Int): Gray {
    val height = (width.toLong() * this.height / this.width).toInt().coerceAtLeast(8)
    val small = Bitmap.createScaledBitmap(this, width, height, true)
    val pixels = IntArray(width * height)
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    return Gray(width, height, FloatArray(pixels.size) { i ->
        val c = pixels[i]
        0.3f * (c shr 16 and 255) + 0.59f * (c shr 8 and 255) + 0.11f * (c and 255)
    })
}
