package epicshot.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageProxy
import epicshot.core.detect.Signal
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Runs the enabled models on their own thread. Frames that arrive while it is busy are skipped. */
class SceneAnalyzer(private val context: Context) : AutoCloseable {
    @Volatile var enabled: Set<Signal> = emptySet()

    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val results = ConcurrentHashMap<Signal, Pair<Long, Float>>()

    // Only touched on the executor
    private val models = mutableMapOf<Signal, VisionModel>()
    private val broken = mutableSetOf<Signal>()

    /** Call from the analysis thread. The image may be closed as soon as this returns. */
    fun offer(image: ImageProxy, timeMs: Long) {
        val wanted = enabled.filter { it in MODEL_SIGNALS }
        if (wanted.isEmpty() || !busy.compareAndSet(false, true)) return
        try {
            val picture = image.toBitmap()
            val degrees = image.imageInfo.rotationDegrees
            executor.execute {
                try {
                    analyze(picture.upright(degrees), timeMs, wanted)
                } finally {
                    busy.set(false)
                }
            }
        } catch (e: RuntimeException) { // Closed meanwhile, or the picture could not be converted
            Log.w(TAG, "Frame skipped", e)
            busy.set(false)
        }
    }

    /** Results that are recent enough. A subject that is not in view has no entry. */
    fun latest(nowMs: Long): Map<Signal, Float> =
        results.filter { (signal, result) -> signal in enabled && nowMs - result.first <= MAX_AGE_MS }.mapValues { it.value.second }

    private fun analyze(picture: Bitmap, timeMs: Long, wanted: List<Signal>) {
        (models.keys - wanted.toSet()).forEach { models.remove(it)?.close(); results.remove(it) }
        for (signal in wanted) {
            if (signal in broken) continue
            try {
                val model = models[signal] ?: createVisionModel(context, signal)?.also { models[signal] = it } ?: continue
                val value = model.analyze(picture, timeMs)
                if (value == null) results.remove(signal) else results[signal] = timeMs to value
            } catch (e: RuntimeException) {
                // One failing model must not stop the others or the motion trigger.
                Log.e(TAG, "$signal switched off", e)
                broken += signal
                results.remove(signal)
            }
        }
    }

    override fun close() {
        executor.execute { models.values.forEach { it.close() }; models.clear() }
        executor.shutdown()
    }

    private companion object {
        const val TAG = "epicshot"
        const val MAX_AGE_MS = 700L
        val MODEL_SIGNALS = setOf(Signal.FACE, Signal.POSE, Signal.OBJECT)
    }
}

fun Bitmap.upright(degrees: Int): Bitmap =
    if (degrees == 0) this
    else Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
