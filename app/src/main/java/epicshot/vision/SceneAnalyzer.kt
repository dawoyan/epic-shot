package epicshot.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageProxy
import epicshot.core.detect.Body
import epicshot.core.detect.Box
import epicshot.core.detect.GroupFace
import epicshot.core.detect.PeopleScorer
import epicshot.core.detect.PetScorer
import epicshot.core.detect.PoseScorer
import epicshot.core.detect.Signal
import epicshot.core.detect.SmileScorer
import epicshot.core.taste.Look
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Turns upright pictures into signals. Used from a single thread. */
class SceneReader(private val context: Context) : AutoCloseable {
    class Reading(
        /** When the picture was taken. */
        val timeMs: Long,
        val signals: Map<Signal, Float>,
        val seen: String,
        val facesOutside: Int = 0,
        /** The raw expression of each face, for the diagnostics. */
        val faces: String = "",
        /** The part of the picture that the Sony sees, and what it looks like. */
        val view: Bitmap? = null,
        val look: Look? = null,
        /** Where the best pet is, in shares of that part. */
        val pet: Box? = null,
        /** A person or a pet is in that part. */
        val subject: Boolean = false,
    )

    private var objects: ObjectFinder? = null
    private var faces: FaceFinder? = null
    private var bodies: BodyFinder? = null
    private var embedder: SceneEmbedder? = null
    private val pets = PetScorer()
    private val smiles = SmileScorer()
    private val poses = PoseScorer()
    private val broken = mutableSetOf<String>()

    fun read(picture: Bitmap, timeMs: Long, wanted: Set<Signal>, sonyFrame: Box): Reading {
        val signals = mutableMapOf<Signal, Float>()
        val found = if (wanted.any { it in NEED_OBJECTS }) attempt("Objects") {
            (objects ?: ObjectFinder(context).also { objects = it }).find(picture, timeMs)
        }.orEmpty() else emptyList()

        if (Signal.OBJECT in wanted) found.maxOfOrNull { it.confidence }?.let { signals[Signal.OBJECT] = it }
        if (Signal.PET in wanted)
            pets.score(timeMs, found.filter { it.name in PETS }, sonyFrame)?.let { signals[Signal.PET] = it }
        val people = found.filter { it.name == PERSON }.map { it.box }
        val allFaces = if (wanted.any { it in NEED_FACES }) attempt("Faces") {
            (faces ?: FaceFinder(context).also { faces = it }).find(picture, timeMs, people)
        }.orEmpty() else emptyList()
        // A smile outside the Sony's view would only give a photo without it.
        val sonyFaces = allFaces.filter { sonyFrame.contains(it.centerX, it.centerY) }
        val group = sonyFaces.map { GroupFace(it.facing, it.reading) }
        if (Signal.FACE in wanted) smiles.score(timeMs, group)?.let { signals[Signal.FACE] = it }
        if (Signal.FUNNY in wanted) sonyFaces.maxOfOrNull { it.reading.funny }?.let { signals[Signal.FUNNY] = it }
        if (Signal.PEOPLE in wanted)
            PeopleScorer.score(people, group, sonyFrame)
                ?.let { signals[Signal.PEOPLE] = it }
        var inFrame = emptyList<Body>()
        if (Signal.POSE in wanted) attempt("Pose") {
            val aspect = picture.width.toFloat() / picture.height
            val inView = (bodies ?: BodyFinder(context).also { bodies = it }).find(picture, timeMs)
                .filter { sonyFrame.contains(it.centerX / aspect, it.centerY) }
            inFrame = inView
            poses.score(timeMs, inView)
        }?.let { signals[Signal.POSE] = it }

        val view = picture.part(sonyFrame)
        val look = attempt("Look") {
            val face = sonyFaces.minByOrNull { abs(it.centerX - sonyFrame.centerX) }
            val body = inFrame.maxByOrNull { it.torso }
            Look(
                (embedder ?: SceneEmbedder(context).also { embedder = it }).embed(view),
                Look.pose(
                    body, face?.reading, face?.facing ?: 0f, face?.centerX ?: 0f, face?.centerY ?: 0f,
                    sonyFrame, picture.width.toFloat() / picture.height,
                ),
            )
        }
        val names = found.groupingBy { it.name }.eachCount().toMutableMap()
        if (allFaces.isNotEmpty()) names["face"] = allFaces.size
        return Reading(
            timeMs, signals, names.entries.joinToString { (name, n) -> if (n > 1) "$n × $name" else name },
            allFaces.size - sonyFaces.size,
            allFaces.joinToString(" | ") { (if (it in sonyFaces) "" else "(outside) ") + it.shape },
            view, look,
            pets.bestBox?.takeIf { Signal.PET in signals }?.let {
                fun x(v: Float) = (v - sonyFrame.left) / sonyFrame.width
                fun y(v: Float) = (v - sonyFrame.top) / sonyFrame.height
                Box(x(it.left), y(it.top), x(it.right), y(it.bottom))
            },
            sonyFaces.isNotEmpty() || found.any { (it.name == PERSON || it.name in PETS) && sonyFrame.contains(it.box.centerX, it.box.centerY) },
        )
    }

    /** One failing model must not stop the others or the motion trigger. */
    private fun <T> attempt(name: String, block: () -> T?): T? {
        if (name in broken) return null
        return try {
            block()
        } catch (e: RuntimeException) {
            Log.e("epicshot", "$name switched off", e)
            broken += name
            null
        }
    }

    override fun close() {
        objects?.close()
        faces?.close()
        bodies?.close()
        embedder?.close()
    }

    private companion object {
        // Faces too: people are the hint where to look for small faces.
        val NEED_OBJECTS = setOf(Signal.OBJECT, Signal.PET, Signal.FACE, Signal.FUNNY, Signal.PEOPLE, Signal.GEMMA)
        val NEED_FACES = setOf(Signal.FACE, Signal.FUNNY, Signal.PEOPLE, Signal.GEMMA)
    }
}

/** Runs the models on their own thread. Frames that arrive while it is busy are skipped. */
class SceneAnalyzer(
    context: Context,
    /** Gets each picture after it was read, on the model thread. */
    private val onPicture: (SceneReader.Reading) -> Unit = {},
) : AutoCloseable {
    @Volatile var enabled: Set<Signal> = emptySet()
    @Volatile var sonyFrame: Box = Box.centered(1f)

    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val reader = SceneReader(context)

    private val _readings = MutableStateFlow<SceneReader.Reading?>(null)
    /** What the models recognised last. */
    val readings = _readings.asStateFlow()
    val reading get() = readings.value

    /** Call from the analysis thread. The image may be closed as soon as this returns. */
    fun offer(image: ImageProxy, timeMs: Long) {
        val wanted = enabled
        if (wanted.none { it in MODEL_SIGNALS } || !busy.compareAndSet(false, true)) return
        try {
            val picture = image.toBitmap()
            val degrees = image.imageInfo.rotationDegrees
            executor.execute {
                try {
                    val upright = picture.upright(degrees)
                    val frame = sonyFrame
                    val reading = reader.read(upright, timeMs, wanted, frame)
                    _readings.value = reading
                    onPicture(reading)
                } finally {
                    busy.set(false)
                }
            }
        } catch (e: RuntimeException) { // Closed meanwhile, or the picture could not be converted
            Log.w("epicshot", "Frame skipped", e)
            busy.set(false)
        }
    }

    override fun close() {
        executor.execute { reader.close() }
        executor.shutdown()
    }

    private companion object {
        val MODEL_SIGNALS = setOf(Signal.FACE, Signal.POSE, Signal.OBJECT, Signal.PET, Signal.PEOPLE, Signal.FUNNY, Signal.GEMMA)
    }
}

fun Bitmap.part(area: Box): Bitmap {
    val x = (area.left * width).toInt().coerceIn(0, width - 1)
    val y = (area.top * height).toInt().coerceIn(0, height - 1)
    return Bitmap.createBitmap(this, x, y, (area.width * width).toInt().coerceIn(1, width - x), (area.height * height).toInt().coerceIn(1, height - y))
}

fun Bitmap.upright(degrees: Int): Bitmap =
    if (degrees == 0) this
    else Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)

/** Scaled down so that no side is longer than [maxSide]. */
fun Bitmap.toJpeg(maxSide: Int, quality: Int): ByteArray {
    val scale = minOf(1f, maxSide.toFloat() / maxOf(width, height))
    val small = if (scale == 1f) this else Bitmap.createScaledBitmap(this, maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()), true)
    return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
}
