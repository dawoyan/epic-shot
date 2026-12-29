package epicshot.core.detect

import kotlin.math.max
import kotlin.math.min

/** Moments between people: everyone looks at the camera, or two people are close together. */
object PeopleScorer {
    private const val MIN_HEIGHT = 0.2f
    /** People who only look at the camera are no moment. This stays below the limit of every preset. */
    const val ONLY_LOOKING = 0.35f

    /** Null with fewer than two people inside [frame]. */
    fun score(people: List<Box>, faces: List<GroupFace>, frame: Box): Float? {
        val near = people.filter { frame.contains(it.centerX, it.centerY) && it.height >= MIN_HEIGHT * frame.height }
        // Faces can be found without their body and the other way round.
        val count = max(near.size, faces.size)
        if (count < 2) return null
        val looking = looking(faces, count)
        val happy = faces.any { it.smiles } && faces.none { it.blinks }
        return max(if (happy) looking else min(looking, ONLY_LOOKING), together(near))
    }

    /** Somebody who looks away, or whose face is not visible, lowers it. */
    private fun looking(faces: List<GroupFace>, count: Int): Float =
        faces.map { it.facing.coerceIn(0f, 1f) * (it.reading.eyesOpen / 0.5f).coerceIn(0f, 1f) }.sum() / count

    /** Two people of similar size in the picture who overlap, such as a hug. A small one is just further away. */
    private fun together(people: List<Box>): Float {
        var best = 0f
        for (i in people.indices) for (j in i + 1 until people.size) {
            val (a, b) = people[i] to people[j]
            if (min(a.height, b.height) < 0.4f * max(a.height, b.height)) continue
            val common = a.intersection(b)
            if (common.area <= 0f) continue
            val overlap = common.width / min(a.width, b.width)
            best = max(best, ((overlap - 0.25f) / 0.35f).coerceIn(0f, 1f))
        }
        return best * 0.9f
    }
}
