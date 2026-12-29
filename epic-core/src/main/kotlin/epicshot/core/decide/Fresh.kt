package epicshot.core.decide

import kotlin.math.abs

/** A picture further away than this from the shutter shows another moment. Start value. */
const val FRESH_MS = 700L

/** The time a Sony a7 III needed from the command to the shutter report, the median of one session. Used in a dry run. */
const val USUAL_SHUTTER_MS = 1100L

/** The candidate nearest to [atMs], or null when none is fresh. */
fun <T : Any> freshest(atMs: Long, candidates: List<T?>, timeMs: (T) -> Long): T? =
    candidates.filterNotNull().minByOrNull { abs(timeMs(it) - atMs) }?.takeIf { abs(timeMs(it) - atMs) <= FRESH_MS }
