package epicshot.core.trigger

data class TriggerConfig(
    val highThreshold: Float = 0.55f,
    val lowThreshold: Float = 0.30f,
    val cooldownMs: Long = 3000,
    val smoothingMs: Long = 300,
    /** Fire this much ahead by extending the rising trend, to make up for Bluetooth and camera delay. */
    val leadMs: Long = 200,
    /** Ignore the first moments while the phone camera settles its exposure. */
    val warmupMs: Long = 2000,
    /** Fire again after this time even when the score stayed high. 0 waits for a new moment. */
    val repeatMs: Long = 8000,
)

enum class TriggerState { WARMUP, ARMED, COOLDOWN, WAITING_FOR_LOW }

data class Decision(val smoothed: Float, val projected: Float, val fire: Boolean, val state: TriggerState)

/** Decides when to fire: smoothing, lead-time projection, hysteresis and cooldown. Not thread safe. */
class TriggerPolicy(private val config: TriggerConfig) {
    private val window = ArrayDeque<Pair<Long, Float>>()
    private val trend = ArrayDeque<Pair<Long, Float>>()
    private var startMs: Long? = null
    private var lastFireMs: Long? = null
    private var armed = true

    fun reset() {
        window.clear()
        trend.clear()
        startMs = null
        lastFireMs = null
        armed = true
    }

    fun onScore(timeMs: Long, score: Float): Decision {
        val start = startMs ?: timeMs.also { startMs = it }
        window.push(timeMs, score, config.smoothingMs)
        val smoothed = window.map { it.second }.average().toFloat()
        trend.push(timeMs, smoothed, TREND_MS)
        val projected = (smoothed + maxOf(0f, slopePerMs()) * config.leadMs).coerceIn(0f, 1f)

        if (!armed && smoothed <= minOf(config.lowThreshold, config.highThreshold)) armed = true
        if (config.repeatMs > 0 && lastFireMs?.let { timeMs - it >= config.repeatMs } == true) armed = true

        val coolingDown = lastFireMs?.let { timeMs - it < config.cooldownMs } ?: false
        val state = when {
            timeMs - start < config.warmupMs -> TriggerState.WARMUP
            coolingDown -> TriggerState.COOLDOWN
            !armed -> TriggerState.WAITING_FOR_LOW
            else -> TriggerState.ARMED
        }
        val fire = state == TriggerState.ARMED && projected >= config.highThreshold
        if (fire) {
            armed = false
            lastFireMs = timeMs
        }
        return Decision(smoothed, projected, fire, state)
    }

    /** Least-squares slope of the smoothed score. */
    private fun slopePerMs(): Float {
        if (trend.size < 3) return 0f
        val t0 = trend.first().first
        val meanT = trend.map { (it.first - t0).toDouble() }.average()
        val meanV = trend.map { it.second.toDouble() }.average()
        var num = 0.0
        var den = 0.0
        for ((t, v) in trend) {
            val dt = (t - t0) - meanT
            num += dt * (v - meanV)
            den += dt * dt
        }
        return if (den == 0.0) 0f else (num / den).toFloat()
    }

    private fun ArrayDeque<Pair<Long, Float>>.push(timeMs: Long, value: Float, keepMs: Long) {
        addLast(timeMs to value)
        while (size > 1 && timeMs - first().first > keepMs) removeFirst()
    }

    private companion object {
        const val TREND_MS = 400L
    }
}
