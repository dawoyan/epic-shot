package epicshot.core.decide

/** Remembers a few things of the last seconds, so that a missed moment can still be shown. Thread safe. */
class Recent<T>(private val spanMs: Long = SPAN_MS, private val everyMs: Long = EVERY_MS) {
    private val items = ArrayDeque<Pair<Long, T>>()

    /** [make] is only called when it is time for another one. */
    @Synchronized fun offer(timeMs: Long, make: () -> T) {
        forget(timeMs)
        if (items.lastOrNull()?.let { timeMs - it.first < everyMs } == true) return
        items.addLast(timeMs to make())
    }

    /** Oldest first. */
    @Synchronized fun last(nowMs: Long): List<Pair<Long, T>> {
        forget(nowMs)
        return items.toList()
    }

    @Synchronized fun clear() = items.clear()

    private fun forget(nowMs: Long) { while (items.isNotEmpty() && nowMs - items.first().first > spanMs) items.removeFirst() }

    companion object {
        // Start values
        const val SPAN_MS = 5000L
        /** A little less than half a second, as pictures do not come exactly on time. */
        const val EVERY_MS = 450L
    }
}
