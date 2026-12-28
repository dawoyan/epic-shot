package epicshot.vision

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import epicshot.core.detect.Body
import epicshot.core.detect.BodyPoint
import epicshot.core.detect.FaceReading
import epicshot.core.detect.PoseScorer
import epicshot.core.detect.Signal
import epicshot.core.detect.faceSignal

/** One MediaPipe model. Used from a single thread, with an upright picture and rising times. */
interface VisionModel : AutoCloseable {
    val signal: Signal
    /** Null when the subject is not in view. */
    fun analyze(picture: Bitmap, timeMs: Long): Float?
}

fun createVisionModel(context: Context, signal: Signal): VisionModel? = when (signal) {
    Signal.FACE -> FaceModel(context)
    Signal.POSE -> PoseModel(context)
    Signal.OBJECT -> ObjectModel(context)
    Signal.MOTION, Signal.BURST -> null
}

private fun model(file: String) = BaseOptions.builder().setModelAssetPath("models/$file").build()

private class FaceModel(context: Context) : VisionModel {
    override val signal = Signal.FACE
    private val task = FaceLandmarker.createFromOptions(
        context,
        FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(model("face_landmarker.task"))
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(3)
            .setOutputFaceBlendshapes(true)
            .build(),
    )

    override fun analyze(picture: Bitmap, timeMs: Long): Float? {
        val faces = task.detectForVideo(BitmapImageBuilder(picture).build(), timeMs).faceBlendshapes().orElse(emptyList())
        return faceSignal(faces.map { shapes ->
            val value = shapes.associate { it.categoryName() to it.score() }
            fun both(name: String) = ((value["${name}Left"] ?: 0f) + (value["${name}Right"] ?: 0f)) / 2
            FaceReading(smile = both("mouthSmile"), eyesOpen = 1 - both("eyeBlink"))
        })
    }

    override fun close() = task.close()
}

private class PoseModel(context: Context) : VisionModel {
    override val signal = Signal.POSE
    private val scorer = PoseScorer()
    private val task = PoseLandmarker.createFromOptions(
        context,
        PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(model("pose_landmarker_lite.task"))
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(2)
            .build(),
    )

    override fun analyze(picture: Bitmap, timeMs: Long): Float? {
        val aspect = picture.width.toFloat() / picture.height
        val bodies = task.detectForVideo(BitmapImageBuilder(picture).build(), timeMs).landmarks().map { points ->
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
        return scorer.score(timeMs, bodies)
    }

    private fun NormalizedLandmark.toBodyPoint(aspect: Float) = BodyPoint(x() * aspect, y(), visibility().orElse(0f))

    override fun close() = task.close()
}

private class ObjectModel(context: Context) : VisionModel {
    override val signal = Signal.OBJECT
    private val task = ObjectDetector.createFromOptions(
        context,
        ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(model("efficientdet_lite0.tflite"))
            .setRunningMode(RunningMode.VIDEO)
            .setMaxResults(5)
            .setScoreThreshold(0.4f)
            .setCategoryAllowlist(SUBJECTS)
            .build(),
    )

    override fun analyze(picture: Bitmap, timeMs: Long): Float? =
        task.detectForVideo(BitmapImageBuilder(picture).build(), timeMs).detections()
            .flatMap { it.categories() }.maxOfOrNull { it.score() }

    override fun close() = task.close()

    private companion object {
        val SUBJECTS = listOf("person", "bird", "cat", "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe", "sports ball", "frisbee")
    }
}
