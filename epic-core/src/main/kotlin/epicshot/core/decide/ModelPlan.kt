package epicshot.core.decide

/**
 * Says when the pose model is worth its time: while the object model or the face model sees a person,
 * and once per [CHECK_MS] without that hint, in case they missed somebody. What the pose model itself
 * finds is no hint, because it also sees a body in a cat.
 */
class PoseGate {
    private var lastRunMs: Long? = null

    fun shouldRun(timeMs: Long, personSeen: Boolean): Boolean {
        val run = personSeen || lastRunMs.let { it == null || timeMs - it >= CHECK_MS }
        if (run) lastRunMs = timeMs
        return run
    }

    companion object {
        const val CHECK_MS = 1000L
    }
}
