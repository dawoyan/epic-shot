package epicshot.core.score

import epicshot.core.detect.Signal

/** [total] is 0..1. [parts] is the signal it comes from. */
data class Score(val total: Float, val parts: Map<Signal, Float>)

/** The strongest signal decides alone: a smile, or people together, or a pet. */
fun bestOf(signals: Map<Signal, Float>): Score {
    val best = signals.filterValues { !it.isNaN() }.maxByOrNull { it.value } ?: return Score(0f, emptyMap())
    val value = best.value.coerceIn(0f, 1f)
    return Score(value, mapOf(best.key to value))
}
