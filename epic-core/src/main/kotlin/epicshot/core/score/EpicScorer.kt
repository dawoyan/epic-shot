package epicshot.core.score

import epicshot.core.detect.Signal

/** [total] is 0..1. [parts] is what each signal added to it, so the parts sum to the total. */
data class Score(val total: Float, val parts: Map<Signal, Float>)

fun interface Scorer {
    fun score(signals: Map<Signal, Float>): Score
}

/** The strongest of the wanted signals decides alone, for "a smile or a pet". */
class BestOfScorer(private val wanted: Set<Signal>) : Scorer {
    override fun score(signals: Map<Signal, Float>): Score {
        val best = signals.filter { (signal, value) -> signal in wanted && !value.isNaN() }.maxByOrNull { it.value }
            ?: return Score(0f, emptyMap())
        val value = best.value.coerceIn(0f, 1f)
        return Score(value, mapOf(best.key to value))
    }
}

/**
 * Weighted average of the enabled signals that are present. A signal is missing when its subject is
 * not in view, such as a smile without a face. It is then left out instead of counting as 0,
 * otherwise a scene without faces could never reach a high score.
 */
class EpicScorer(weights: Map<Signal, Float>) : Scorer {
    private val active = weights.filterValues { it > 0f }

    override fun score(signals: Map<Signal, Float>): Score {
        val present = active.filterKeys { signals[it]?.isNaN() == false }
        val weightSum = present.values.sum()
        val parts = present.mapValues { (signal, weight) ->
            signals.getValue(signal).coerceIn(0f, 1f) * weight / weightSum
        }
        return Score(parts.values.sum().coerceIn(0f, 1f), parts)
    }
}
