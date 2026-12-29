package epicshot.core.decide

/** How long the models need per picture, and from that how old a result may be. Safe to use from several threads. */
class ModelPace {
    private val durations = ArrayDeque<Long>()
    private val finished = ArrayDeque<Long>()
    private var warmedUp = false

    /** [startMs] is when the picture was taken, [endMs] when its result was ready. */
    @Synchronized fun add(startMs: Long, endMs: Long) {
        finished.addLast(endMs)
        while (endMs - finished.first() > RATE_MS) finished.removeFirst()
        // The first picture also loads the models, which says nothing about the pace.
        if (!warmedUp) { warmedUp = true; return }
        durations.addLast(endMs - startMs)
        if (durations.size > RECENT) durations.removeFirst()
    }

    @get:Synchronized val medianMs: Long? get() = durations.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

    val ageLimitMs: Long get() = ((medianMs ?: 0) * AGE_FACTOR).toLong().coerceIn(MIN_AGE_MS, MAX_AGE_MS)

    /** Results are already too old when they arrive. */
    @get:Synchronized val tooSlow: Boolean get() = durations.size >= 3 && medianMs!! >= MAX_AGE_MS

    @Synchronized fun perSecond(nowMs: Long): Float {
        while (finished.isNotEmpty() && nowMs - finished.first() > RATE_MS) finished.removeFirst()
        return finished.size * 1000f / RATE_MS
    }

    companion object {
        // Start values
        const val AGE_FACTOR = 2.5f
        const val MIN_AGE_MS = 700L
        const val MAX_AGE_MS = 2000L
        private const val RECENT = 15
        private const val RATE_MS = 5000L
    }
}
