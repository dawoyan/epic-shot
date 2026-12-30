package epicshot.core.taste

import epicshot.core.detect.Body
import epicshot.core.detect.Box
import epicshot.core.detect.FaceReading
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What a picture looks like, in numbers that can be compared: [scene] is the image model's
 * fingerprint, [pose] the main person's posture, expression and place. Null without a person.
 */
class Look(val scene: FloatArray, val pose: FloatArray?) {

    /** 0 for unrelated pictures, 1 for the same one. */
    fun similarity(other: Look): Float {
        val s = ((cosine(scene, other.scene) - UNRELATED) / (1 - UNRELATED)).coerceIn(0f, 1f)
        val p = pose
        val q = other.pose
        return when {
            p == null && q == null -> s
            p == null || q == null || p.size != q.size -> 0.3f * s
            // The posture counts more: at one place, all pictures have nearly the same scene.
            else -> 0.3f * s + 0.7f * posture(p, q)
        }
    }

    private fun posture(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += (a[i] - b[i]).pow(2)
        return exp(-sum / a.size / (2 * POSE_WIDTH * POSE_WIDTH))
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var ab = 0f
        var aa = 0f
        var bb = 0f
        for (i in a.indices) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return if (aa == 0f || bb == 0f) 0f else ab / sqrt(aa * bb)
    }

    companion object {
        private const val UNRELATED = 0.4f
        private const val POSE_WIDTH = 0.2f
        /** Where smile, funny, eyes open and facing are in [pose]: behind seven points with two values each. */
        const val FACE_AT = 14

        /** Null when neither a face nor a body was found. Positions are within [frame], the Sony's view. */
        fun pose(body: Body?, face: FaceReading?, facing: Float, faceX: Float, faceY: Float, frame: Box, aspect: Float): FloatArray? {
            if (body == null && face == null) return null
            val values = ArrayList<Float>()
            fun point(x: Float, y: Float) { values += (x / 2).coerceIn(-1f, 1f); values += (y / 2).coerceIn(-1f, 1f) }
            if (body != null) {
                // Around the middle of the hips, in torso lengths, so that distance does not matter.
                (body.wrists + body.ankles + body.shoulders + body.nose).forEach {
                    if (it.visible) point((it.x - body.centerX) / body.torso, (it.y - body.centerY) / body.torso) else point(0f, 0f)
                }
            } else {
                repeat(7) { point(0f, 0f) }
            }
            values += face?.smile ?: 0f
            values += face?.funny ?: 0f
            values += face?.eyesOpen ?: 0f
            values += facing
            val x = if (face != null) faceX else body!!.centerX / aspect
            val y = if (face != null) faceY else body!!.centerY
            values += ((x - frame.centerX) / frame.width).coerceIn(-1f, 1f)
            values += ((y - frame.centerY) / frame.height).coerceIn(-1f, 1f)
            return values.toFloatArray()
        }
    }
}

/** Why a picture is disliked. Only what is wrong with the moment itself may hold back similar ones. */
enum class DislikeReason(val teaches: Boolean) { BAD_MOMENT(true), BAD_LOOK(true), WRONG_TIMING(false), BAD_PICTURE(false) }

/** How often the taste score would have said the same as the user. */
data class Agreement(val same: Int, val of: Int) { val percent get() = same * 100 / of }

/** What the user likes, learned from rated pictures: a new one is judged by the rated ones it resembles most. */
class Taste(private val liked: List<Look>, private val disliked: List<Look>) {
    val ready get() = liked.size + disliked.size >= MIN_RATINGS && liked.size >= MIN_EACH && disliked.size >= MIN_EACH

    /** 0 disliked, 0.5 no opinion, 1 liked. Null until there are enough ratings of both kinds. */
    fun score(look: Look): Float? {
        if (!ready) return null
        val yes = liked.sumOf { weight(it, look) }
        val no = disliked.sumOf { weight(it, look) }
        return ((yes + DOUBT / 2) / (yes + no + DOUBT)).toFloat()
    }

    /** Judges every rated picture by all the others. Null while there are too few ratings. This only informs. */
    fun agreement(): Agreement? {
        if (liked.size + disliked.size < MIN_FOR_AGREEMENT) return null
        val yes = liked.mapNotNull { Taste(liked - it, disliked).score(it) }.map { it > 0.5f }
        val no = disliked.mapNotNull { Taste(liked, disliked - it).score(it) }.map { it < 0.5f }
        val all = yes + no
        return if (all.isEmpty()) null else Agreement(all.count { it }, all.size)
    }

    /** Only close resemblance counts, so many vaguely similar pictures cannot outvote it. */
    private fun weight(a: Look, b: Look) = a.similarity(b).toDouble().pow(6)

    companion object {
        const val MIN_RATINGS = 10
        const val MIN_EACH = 3
        // Start values
        const val MIN_FOR_AGREEMENT = 50
        /** Disliked pictures may lower a smile this far. A full smile then still fires with "Normal". */
        const val LEAST_SMILE = 0.6f
        private const val DOUBT = 0.5

        /** As a signal that can fire: a clear like only. */
        fun signal(score: Float) = ((score - 0.5f) / 0.4f).coerceIn(0f, 1f)

        /** What remains of any other score when the picture resembles disliked ones. */
        fun brake(score: Float) = (score / 0.35f).coerceIn(0f, 1f)
    }
}
