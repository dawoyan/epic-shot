package epicshot.vision

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import epicshot.core.detect.Body
import epicshot.core.detect.BodyPoint
import epicshot.core.detect.Box
import epicshot.core.detect.FaceReading
import epicshot.core.detect.SeenObject
import epicshot.core.detect.funnyFace
import kotlin.math.abs
import kotlin.math.max

// The MediaPipe models. Each is used from a single thread, with an upright picture and rising times.

private fun model(file: String) = BaseOptions.builder().setModelAssetPath("models/$file").build()

val PETS = setOf("bird", "cat", "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe")
const val PERSON = "person"

/** Finds people, animals and balls. */
class ObjectFinder(context: Context) : AutoCloseable {
    private val task = ObjectDetector.createFromOptions(
        context,
        ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(model("efficientdet_lite0.tflite"))
            .setRunningMode(RunningMode.VIDEO)
            .setMaxResults(8)
            .setScoreThreshold(0.4f)
            .setCategoryAllowlist((PETS + PERSON + "sports ball" + "frisbee").toList())
            .build(),
    )

    fun find(picture: Bitmap, timeMs: Long): List<SeenObject> =
        task.detectForVideo(BitmapImageBuilder(picture).build(), timeMs).detections().mapNotNull { found ->
            val category = found.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
            val b = found.boundingBox()
            val w = picture.width.toFloat()
            val h = picture.height.toFloat()
            SeenObject(category.categoryName(), category.score(), Box(b.left / w, b.top / h, b.right / w, b.bottom / h))
        }

    override fun close() = task.close()
}

data class SeenFace(val reading: FaceReading, val facing: Float, val centerX: Float, val centerY: Float, val shape: String)

/**
 * Reads smiles and eyes. The model only finds faces that fill a good part of its picture, so
 * people whose face was not found are looked at again in an enlarged cut-out of their upper body.
 */
class FaceFinder(private val context: Context) : AutoCloseable {
    private val whole = create(RunningMode.VIDEO, 5)
    private val cutOutTask = lazy { create(RunningMode.IMAGE, 1) }

    private fun create(mode: RunningMode, faces: Int) = FaceLandmarker.createFromOptions(
        context,
        FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(model("face_landmarker.task"))
            .setRunningMode(mode)
            .setNumFaces(faces)
            .setOutputFaceBlendshapes(true)
            .build(),
    )

    fun find(picture: Bitmap, timeMs: Long, people: List<Box>): List<SeenFace> {
        val faces = whole.detectForVideo(BitmapImageBuilder(picture).build(), timeMs).toFaces(FULL)
        val missed = people.filter { p -> faces.none { p.contains(it.centerX, it.centerY) } }
            .sortedByDescending { it.area }.take(MAX_CUT_OUTS)
        return faces + missed.flatMap { person ->
            val area = headArea(person, picture)
            val cut = cutOut(picture, area) ?: return@flatMap emptyList()
            cutOutTask.value.detect(BitmapImageBuilder(cut).build()).toFaces(area)
        }
    }

    /** A square, in pixels, around the top of the person. A close person fills it with head and shoulders. */
    private fun headArea(person: Box, picture: Bitmap): Box {
        val w = person.width * picture.width
        val h = person.height * picture.height
        val side = max(minOf(w * 1.1f, h * 0.6f), w * 0.6f)
        val cx = person.centerX * picture.width
        val top = person.top * picture.height - side * 0.1f
        return Box(
            (cx - side / 2) / picture.width, top / picture.height,
            (cx + side / 2) / picture.width, (top + side) / picture.height,
        ).intersection(FULL)
    }

    private fun cutOut(picture: Bitmap, area: Box): Bitmap? {
        val x = (area.left * picture.width).toInt()
        val y = (area.top * picture.height).toInt()
        val w = minOf((area.width * picture.width).toInt(), picture.width - x)
        val h = minOf((area.height * picture.height).toInt(), picture.height - y)
        if (w < MIN_CUT_OUT || h < MIN_CUT_OUT) return null
        return Bitmap.createBitmap(picture, x, y, w, h)
    }

    /** Where the tip of the nose lies between the cheeks: the middle when the face looks at the camera. */
    private fun facing(points: List<NormalizedLandmark>): Float {
        val left = points[234].x()
        val width = points[454].x() - left
        if (abs(width) < 1e-4f) return 0f
        return (1f - (abs((points[1].x() - left) / width - 0.5f) - 0.08f) / 0.22f).coerceIn(0f, 1f)
    }

    private fun FaceLandmarkerResult.toFaces(area: Box): List<SeenFace> {
        val shapes = faceBlendshapes().orElse(emptyList())
        return faceLandmarks().zip(shapes).map { (points, shape) ->
            val value = shape.associate { it.categoryName() to it.score() }
            val facing = facing(points)
            fun both(name: String) = ((value["${name}Left"] ?: 0f) + (value["${name}Right"] ?: 0f)) / 2
            SeenFace(
                FaceReading(smile = both("mouthSmile"), eyesOpen = 1 - both("eyeBlink"), mouthOpen = value["jawOpen"] ?: 0f, funny = funnyFace(value, facing)),
                facing,
                area.left + points.map { it.x() }.average().toFloat() * area.width,
                area.top + points.map { it.y() }.average().toFloat() * area.height,
                value.entries.filter { it.key != "_neutral" && !it.key.startsWith("eyeLook") && !it.key.startsWith("browDown") && it.value >= 0.15f }.sortedByDescending { it.value }.take(5)
                    .joinToString(" ") { "${it.key}=%.2f".format(java.util.Locale.ROOT, it.value) },
            )
        }
    }

    override fun close() {
        whole.close()
        if (cutOutTask.isInitialized()) cutOutTask.value.close()
    }

    private companion object {
        val FULL = Box(0f, 0f, 1f, 1f)
        const val MAX_CUT_OUTS = 3
        const val MIN_CUT_OUT = 32
    }
}

/** A fingerprint of the picture: similar pictures get similar numbers. */
class SceneEmbedder(context: Context) : AutoCloseable {
    private val task = ImageEmbedder.createFromOptions(
        context,
        ImageEmbedder.ImageEmbedderOptions.builder().setBaseOptions(model("image_embedder.tflite")).setL2Normalize(true).build(),
    )

    fun embed(picture: Bitmap): FloatArray =
        task.embed(BitmapImageBuilder(picture).build()).embeddingResult().embeddings().first().floatEmbedding()

    override fun close() = task.close()
}

class BodyFinder(context: Context) : AutoCloseable {
    private val task = PoseLandmarker.createFromOptions(
        context,
        PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(model("pose_landmarker_lite.task"))
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(2)
            .build(),
    )

    fun find(picture: Bitmap, timeMs: Long): List<Body> {
        val aspect = picture.width.toFloat() / picture.height
        return task.detectForVideo(BitmapImageBuilder(picture).build(), timeMs).landmarks().map { points ->
            fun point(i: Int) = points[i].toBodyPoint(aspect)
            // Indices of the 33 MediaPipe pose landmarks
            Body(
                nose = point(0),
                shoulders = listOf(point(11), point(12)),
                hips = listOf(point(23), point(24)),
                wrists = listOf(point(15), point(16)),
                ankles = listOf(point(27), point(28)),
            )
        }
    }

    private fun NormalizedLandmark.toBodyPoint(aspect: Float) = BodyPoint(x() * aspect, y(), visibility().orElse(0f))

    override fun close() = task.close()
}
