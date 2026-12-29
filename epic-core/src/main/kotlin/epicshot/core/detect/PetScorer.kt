package epicshot.core.detect

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A rectangle in shares of the picture, 0..1, y pointing down. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area get() = max(0f, width) * max(0f, height)

    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom

    fun intersection(other: Box) =
        Box(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))

    companion object {
        /** The middle part of the picture, for a camera with a narrower view than the phone. */
        fun centered(share: Float) = share.coerceIn(0.1f, 1f).let { Box(0.5f - it / 2, 0.5f - it / 2, 0.5f + it / 2, 0.5f + it / 2) }
    }
}

data class SeenObject(val name: String, val confidence: Float, val box: Box)

/**
 * How good a photo of the pet would be now: all of it inside [frame], large enough, near the
 * middle and holding still. All four have to be right, so they are multiplied. Which way the pet
 * looks is not known: the detector only reports where it is.
 */
class PetScorer(
    private val smallShare: Float = 0.15f,
    private val largeShare: Float = 0.35f,
    private val stillSpeed: Float = 0.15f,
    private val fastSpeed: Float = 1.0f,
) {
    private var previous: List<SeenObject> = emptyList()
    private var previousMs = 0L

    /** Where the best pet was in the last picture. */
    var bestBox: Box? = null
        private set

    /** Null when no pet is in view. */
    fun score(timeMs: Long, pets: List<SeenObject>, frame: Box): Float? {
        val seconds = (timeMs - previousMs) / 1000f
        val old = if (seconds in 0.02f..1.5f) previous else emptyList()
        previous = pets
        previousMs = timeMs
        val best = pets.map { pet ->
            pet.box to whole(pet.box, frame) * size(pet.box, frame) * middle(pet.box, frame) * still(pet.box, old, seconds, frame)
        }.maxByOrNull { it.second }
        bestBox = best?.first
        return best?.second
    }

    private fun whole(box: Box, frame: Box): Float {
        if (box.area <= 0f) return 0f
        // A box that touches the edge of the picture usually continues outside.
        val cutByPicture = box.left < EDGE || box.top < EDGE || box.right > 1 - EDGE || box.bottom > 1 - EDGE
        val inside = box.intersection(frame).area / box.area
        return ramp(inside, 0.80f, 0.95f) * if (cutByPicture) 0.4f else 1f
    }

    private fun size(box: Box, frame: Box) = ramp(max(box.width / frame.width, box.height / frame.height), smallShare, largeShare)

    private fun middle(box: Box, frame: Box): Float {
        val away = hypot((box.centerX - frame.centerX) / frame.width, (box.centerY - frame.centerY) / frame.height)
        return 1f - 0.5f * ramp(away, 0.15f, 0.5f)
    }

    /** A pet seen for the first time has not proved yet that it holds still. */
    private fun still(box: Box, old: List<SeenObject>, seconds: Float, frame: Box): Float {
        val moved = old.minOfOrNull {
            hypot((it.box.centerX - box.centerX) / frame.width, (it.box.centerY - box.centerY) / frame.height)
        } ?: return 0.3f
        return 1f - 0.7f * ramp(moved / seconds, stillSpeed, fastSpeed)
    }

    private fun ramp(value: Float, zeroAt: Float, oneAt: Float) = ((value - zeroAt) / (oneAt - zeroAt)).coerceIn(0f, 1f)

    private companion object {
        const val EDGE = 0.01f
    }
}
