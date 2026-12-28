package epicshot.core.trigger

/** Analysis rate for a thermal status as defined by Android's PowerManager (0 none .. 6 shutdown). */
fun analysisFps(requested: Int, thermalStatus: Int): Int = when {
    thermalStatus >= 3 -> minOf(requested, 3)       // severe or worse
    thermalStatus == 2 -> minOf(requested, maxOf(4, requested / 2)) // moderate
    else -> requested
}.coerceAtLeast(1)

/** Lets frames through at no more than the given rate, without drifting below it. */
class FrameThrottle {
    private var nextMs: Long? = null

    fun accept(timeMs: Long, fps: Int): Boolean {
        val interval = 1000L / fps
        val due = nextMs
        // Camera frames come at fixed steps, so accept one that is only slightly early.
        if (due != null && timeMs < due - interval / 4) return false
        nextMs = if (due == null || timeMs - due > interval) timeMs + interval else due + interval
        return true
    }

    fun reset() {
        nextMs = null
    }
}
