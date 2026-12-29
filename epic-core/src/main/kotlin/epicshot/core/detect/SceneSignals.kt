package epicshot.core.detect

import kotlin.math.hypot
import kotlin.math.max

/** Smile, eyes and mouth, each 0..1, averaged over left and right. */
data class FaceReading(val smile: Float, val eyesOpen: Float, val mouthOpen: Float = 0f, val funny: Float = 0f)

/** Few people reach 1 on MediaPipe's smile scale, so a clear smile already counts in full. */
private const val FULL_SMILE = 0.7f

/** Closed eyes spoil a smile, but not a laugh: a smile with an open mouth counts in full. */
fun smileOf(face: FaceReading): Float {
    val eyes = face.eyesOpen / 0.5f
    val laugh = face.mouthOpen / 0.3f
    return (face.smile / FULL_SMILE).coerceIn(0f, 1f) * maxOf(eyes, laugh).coerceIn(0f, 1f)
}

/** A face in a group. [facing] is 1 when it looks at the camera and 0 in profile. */
data class GroupFace(val facing: Float, val reading: FaceReading) {
    val smiles get() = smileOf(reading) >= SMILES
    /** Would be the one with closed eyes in the photo. Somebody who laughs may close them. */
    val blinks get() = facing >= 0.5f && reading.eyesOpen < EYES_CLOSED && !smiles

    private companion object {
        // Start values
        const val SMILES = 0.5f
        const val EYES_CLOSED = 0.3f
    }
}

/**
 * The best smile counts, but it waits while another person who faces the camera has closed eyes.
 * After [patienceMs] it no longer waits, so that one person cannot block every photo.
 */
class SmileScorer(private val patienceMs: Long = 3000) {
    private var waitingSinceMs: Long? = null
    private var lastSmileMs = 0L

    /** Null without a face. */
    fun score(timeMs: Long, faces: List<GroupFace>): Float? {
        val best = faces.maxByOrNull { smileOf(it.reading) } ?: return null
        val smile = smileOf(best.reading)
        if (best.smiles) lastSmileMs = timeMs
        else if (timeMs - lastSmileMs > SMILE_GAP_MS) waitingSinceMs = null
        if (!best.smiles || faces.none { it.blinks }) return smile
        val since = waitingSinceMs ?: timeMs.also { waitingSinceMs = it }
        return if (timeMs - since >= patienceMs) smile else smile * WAIT
    }

    private companion object {
        /** A smile that is lost for an instant goes on. */
        const val SMILE_GAP_MS = 1000L
        /** Below the limit of every preset. */
        const val WAIT = 0.3f
    }
}

/** A body point in units of the picture height, y pointing down. */
data class BodyPoint(val x: Float, val y: Float, val visibility: Float) {
    val visible get() = visibility >= 0.5f
}

/** The body points that matter here, left and right. */
data class Body(
    val nose: BodyPoint,
    val shoulders: List<BodyPoint>,
    val hips: List<BodyPoint>,
    val wrists: List<BodyPoint>,
    val ankles: List<BodyPoint>,
) {
    val centerX get() = hips.map { it.x }.average().toFloat()
    val centerY get() = hips.map { it.y }.average().toFloat()
    /** Shoulder to hip distance, used as the scale so that near and far people count the same. */
    val torso get() = max(
        0.05f,
        hypot(shoulders.map { it.x }.average().toFloat() - centerX, shoulders.map { it.y }.average().toFloat() - centerY),
    )
}

/** Raised hands, or a body that moves fast (a jump, a kick, a throw). */
class PoseScorer(private val fullSpeed: Float = 4f) {
    private var previous: List<Body> = emptyList()
    private var previousMs = 0L

    /** Null when nobody is in view. */
    fun score(timeMs: Long, bodies: List<Body>): Float? {
        val seconds = (timeMs - previousMs) / 1000f
        val old = if (seconds in 0.02f..1f) previous else emptyList()
        previous = bodies
        previousMs = timeMs
        return bodies.maxOfOrNull { body ->
            val before = old.minByOrNull { hypot(it.centerX - body.centerX, it.centerY - body.centerY) }
            max(handsUp(body), before?.let { speed(it, body, seconds) } ?: 0f)
        }
    }

    private fun handsUp(body: Body): Float {
        if (!body.nose.visible) return 0f
        return when (body.wrists.count { it.visible && it.y < body.nose.y }) {
            0 -> 0f
            1 -> 0.4f // Could be scratching the head
            else -> 1f
        }
    }

    private fun speed(before: Body, now: Body, seconds: Float): Float {
        // Another person, not the same one moving.
        if (hypot(before.centerX - now.centerX, before.centerY - now.centerY) > 2 * now.torso) return 0f
        val moves = (before.wrists + before.ankles + before.hips).zip(now.wrists + now.ankles + now.hips)
            .filter { (a, b) -> a.visible && b.visible }
            .map { (a, b) -> hypot(a.x - b.x, a.y - b.y) }
        if (moves.isEmpty()) return 0f
        return (moves.average().toFloat() / now.torso / seconds / fullSpeed).coerceIn(0f, 1f)
    }
}
