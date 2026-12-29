package epicshot.core.area

import epicshot.core.detect.Box
import kotlin.math.sqrt

enum class AreaState {
    /** Looking for the Sony's area. No photos meanwhile, but only for a limited time. */
    SEARCHING,
    FOUND,
    /** Not found, so the whole phone picture counts. Still looks for it now and then. */
    WHOLE,
}

/** Decides which part of the phone's picture counts, from searches and movements of the phone. */
class AreaKeeper(startMs: Long) {
    @get:Synchronized var state = AreaState.SEARCHING
        private set
    /** The part that counts. */
    @get:Synchronized var frame = FULL
        private set
    private var restSinceMs = startMs
    private var searchingSinceMs = startMs
    private var nextMs = startMs
    private var last: Box? = null

    @Synchronized fun wantsSearch(nowMs: Long) = state != AreaState.FOUND && nowMs >= nextMs

    /** The phone was turned, so the old area is wrong. */
    @Synchronized fun onMoved(nowMs: Long) {
        if (state == AreaState.FOUND) searchingSinceMs = nowMs
        if (state != AreaState.WHOLE) state = AreaState.SEARCHING
        frame = FULL
        last = null
        restSinceMs = nowMs
        nextMs = nowMs + SETTLE_MS
    }

    /** [match] is null when nothing was found. [startedMs] is when the searched picture was taken. */
    @Synchronized fun onSearched(startedMs: Long, nowMs: Long, match: AreaMatch?) {
        if (state == AreaState.FOUND || startedMs < restSinceMs) return
        val box = match?.takeIf { it.sure }?.box
        val before = last
        last = box
        // Twice the same place. One lucky wrong match must not hide a part of the scene.
        if (box != null && before != null && overlap(box, before) >= AGREE) {
            state = AreaState.FOUND
            frame = box.intersection(FULL)
            return
        }
        if (nowMs - restSinceMs >= GIVE_UP_MS || nowMs - searchingSinceMs >= AT_MOST_MS) state = AreaState.WHOLE
        nextMs = nowMs + if (box == null && state == AreaState.WHOLE) AGAIN_MS else SOON_MS
    }

    private fun overlap(a: Box, b: Box) = a.intersection(b).area.let { it / (a.area + b.area - it) }

    companion object {
        private val FULL = Box(0f, 0f, 1f, 1f)
        const val SETTLE_MS = 1000L
        const val SOON_MS = 500L
        const val GIVE_UP_MS = 12_000L
        const val AT_MOST_MS = 60_000L
        const val AGAIN_MS = 10_000L
        const val AGREE = 0.75f
    }
}

/** Adds up how far the phone was turned, from its gyroscope. Sliding it sideways without turning is not noticed. */
class TurnWatch {
    private var x = 0f
    private var y = 0f
    private var z = 0f
    private var lastNs: Long? = null
    private var stillNs = 0L

    /** Turning speeds in radians per second. True once the phone was turned by [LIMIT] degrees. */
    fun onTurn(timeNs: Long, vx: Float, vy: Float, vz: Float): Boolean {
        val dt = lastNs?.let { timeNs - it } ?: 0L
        lastNs = timeNs
        if (dt <= 0 || dt > MAX_GAP_NS) return false
        val speed = sqrt(vx * vx + vy * vy + vz * vz)
        if (speed < STILL) {
            stillNs += dt
            // A bump that swung back is over.
            if (stillNs > REST_NS) { x = 0f; y = 0f; z = 0f }
            return false
        }
        stillNs = 0
        val s = dt / 1e9f
        x += vx * s; y += vy * s; z += vz * s
        if (Math.toDegrees(sqrt(x * x + y * y + z * z).toDouble()) < LIMIT) return false
        x = 0f; y = 0f; z = 0f
        return true
    }

    companion object {
        const val LIMIT = 2f
        private const val STILL = 0.02f
        private const val REST_NS = 1_000_000_000L
        private const val MAX_GAP_NS = 1_000_000_000L
    }
}

/** This part of the upright picture as it lies on a screen. [quarters] is how often the phone is turned to the left. */
fun Box.onScreen(mirrored: Boolean, quarters: Int): Box {
    fun point(u: Float, v: Float): Pair<Float, Float> {
        val m = if (mirrored) 1 - u else u
        return when (Math.floorMod(quarters, 4)) {
            0 -> m to v
            1 -> 1 - v to m
            2 -> 1 - m to 1 - v
            else -> v to 1 - m
        }
    }
    val (ax, ay) = point(left, top)
    val (bx, by) = point(right, bottom)
    return Box(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by))
}
