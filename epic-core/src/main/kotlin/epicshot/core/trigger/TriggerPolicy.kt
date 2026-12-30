package epicshot.core.trigger

import epicshot.core.detect.PeopleScorer

data class TriggerConfig(
    val highThreshold: Float = 0.55f,
    val lowThreshold: Float = 0.30f,
    val cooldownMs: Long = 8000,
    val smoothingMs: Long = 300,
    /** Fire this much ahead by extending the rising trend, to make up for Bluetooth and camera delay. */
    val leadMs: Long = 200,
    /** Ignore the first moments while the phone camera settles its exposure. */
    val warmupMs: Long = 2000,
    /** Fire again after this time even when the score stayed high. 0 waits for a new moment. */
    val repeatMs: Long = 20_000,
    /** The moment is only over when the score stayed low for this long. One lost face is not the end of a smile. */
    val rearmMs: Long = 1500,
)

/** How eager to be, as one choice. */
enum class Amount(val trigger: TriggerConfig) {
    FEWER(TriggerConfig(highThreshold = 0.75f, lowThreshold = 0.4f, cooldownMs = 15_000, repeatMs = 0)),
    NORMAL(TriggerConfig()),
    MORE(TriggerConfig(highThreshold = 0.4f, lowThreshold = 0.25f, cooldownMs = 3000, repeatMs = 8000)),
}

enum class TriggerState { WARMUP, ARMED, COOLDOWN, WAITING_FOR_LOW }

data class Decision(
    val smoothed: Float, val projected: Float, val fire: Boolean, val state: TriggerState,
    /** The moment is good enough, whether or not a photo is possible now. */
    val wanted: Boolean = fire,
)

/** Decides when to fire: smoothing, lead-time projection, hysteresis and cooldown. Not thread safe. */
class TriggerPolicy(private var config: TriggerConfig) {
    private val window = ArrayDeque<Pair<Long, Float>>()
    private val trend = ArrayDeque<Pair<Long, Float>>()
    private var startMs: Long? = null
    private var lastFireMs: Long? = null
    private var armed = true
    private var lowSinceMs: Long? = null
    private var retried = false
    private var interruptions = 0

    /** Changes the rules but keeps what happened so far, above all the pause. */
    fun configure(new: TriggerConfig) { config = new }

    /** The last trigger gave no photo. It may try once more while the moment lasts. */
    fun missed() {
        if (retried) return
        retried = true
        again()
    }

    /** The connection failed, which says nothing about the moment. Limited, so that it cannot go on forever. */
    fun interrupted() {
        if (interruptions >= MAX_INTERRUPTIONS) return
        interruptions++
        again()
    }

    private fun again() {
        armed = true
        lastFireMs = null
    }

    private fun newMoment() {
        armed = true
        retried = false
        interruptions = 0
    }

    /** With [canFire] false nothing is used up: neither the moment nor the pause. With [expected] it fires although the score is still low. */
    fun onScore(timeMs: Long, score: Float, canFire: Boolean = true, expected: Boolean = false): Decision {
        val start = startMs ?: timeMs.also { startMs = it }
        window.push(timeMs, score, config.smoothingMs)
        val smoothed = window.map { it.second }.average().toFloat()
        trend.push(timeMs, smoothed, TREND_MS)
        val projected = (smoothed + maxOf(0f, slopePerMs()) * config.leadMs).coerceIn(0f, 1f)

        if (smoothed <= minOf(config.lowThreshold, config.highThreshold)) {
            val since = lowSinceMs ?: timeMs.also { lowSinceMs = it }
            if (timeMs - since >= config.rearmMs) newMoment()
        } else {
            lowSinceMs = null
        }
        if (config.repeatMs > 0 && lastFireMs?.let { timeMs - it >= config.repeatMs } == true) newMoment()

        val coolingDown = lastFireMs?.let { timeMs - it < config.cooldownMs } ?: false
        val state = when {
            timeMs - start < config.warmupMs -> TriggerState.WARMUP
            coolingDown -> TriggerState.COOLDOWN
            !armed -> TriggerState.WAITING_FOR_LOW
            else -> TriggerState.ARMED
        }
        val wanted = state == TriggerState.ARMED && (expected || projected >= config.highThreshold &&
            // The trend may be ahead, but it must not fire on a moment that is already over.
            score >= maxOf(config.highThreshold * MIN_NOW, minOf(config.highThreshold, NO_LEAD_BELOW)))
        val fire = wanted && canFire
        if (fire) {
            armed = false
            lastFireMs = timeMs
        }
        return Decision(smoothed, projected, fire, state, wanted)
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
        const val MIN_NOW = 0.8f
        /** The trend must not lift people who only look at the camera over the limit of the lowest preset. */
        const val NO_LEAD_BELOW = PeopleScorer.ONLY_LOOKING + 0.01f
        const val MAX_INTERRUPTIONS = 3
    }
}
