package epicshot.core.score

import epicshot.core.detect.Signal

/** [total] is 0..1. [parts] is what each signal added to it, so the parts sum to the total. */
data class Score(val total: Float, val parts: Map<Signal, Float>)

/**
 * Weighted average of the enabled signals. An enabled signal that is missing counts as 0, so
 * the total only reaches 1 when every enabled signal is at its maximum.
 */
class EpicScorer(private val weights: Map<Signal, Float>) {
    private val active = weights.filterValues { it > 0f }
    private val weightSum = active.values.sum()

    fun score(signals: Map<Signal, Float>): Score {
        if (weightSum <= 0f) return Score(0f, emptyMap())
        val parts = active.mapValues { (signal, weight) ->
            val value = signals[signal]?.takeUnless { it.isNaN() } ?: 0f
            value.coerceIn(0f, 1f) * weight / weightSum
        }
        return Score(parts.values.sum().coerceIn(0f, 1f), parts)
    }
}
