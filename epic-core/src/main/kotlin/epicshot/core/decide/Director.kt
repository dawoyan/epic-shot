package epicshot.core.decide

import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.score.Score
import epicshot.core.score.Scorer
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import epicshot.core.trigger.Decision
import epicshot.core.trigger.TriggerConfig
import epicshot.core.trigger.TriggerPolicy
import epicshot.core.trigger.TriggerState

data class DirectorConfig(
    val trigger: TriggerConfig,
    val active: Set<Signal>,
    val scorer: Scorer,
    /** Nothing is decided while the models have no recent result. */
    val waitForModels: Boolean = true,
)

/** What the models found in one picture. */
class Observation(
    /** When the picture was taken. */
    val timeMs: Long,
    val signals: Map<Signal, Float>,
    val look: Look? = null,
)

class Step(
    val signals: Map<Signal, Float>,
    val score: Score,
    val decision: Decision,
    /** Start a fire sequence now. [Director.onOutcome] must follow. */
    val fire: Boolean,
    /** A moment passes because the Sony is not ready. True at most once in a while. */
    val reportNotReady: Boolean = false,
)

/**
 * Decides when to take a photo. It has no Android code: the service feeds it with results and
 * carries out what it says. It lives as long as a session, so changed settings do not make it
 * forget the pause or the last shot. Safe to use from several threads.
 */
class Director(config: DirectorConfig) {
    val pace = ModelPace()
    private var config = config
    private val policy = TriggerPolicy(config.trigger)
    private var latest: Observation? = null
    private var last = Step(emptyMap(), Score(0f, emptyMap()), Decision(0f, 0f, false, TriggerState.WARMUP), false)
    private var firing = false
    private var reportedNotReadyMs: Long? = null

    private var lastShot: Look? = null
    private var tasteScore: Float? = null

    /** True while the picture still looks like the last one that was photographed. */
    @get:Synchronized var sameAsLastShot = false
        private set

    @Synchronized fun configure(new: DirectorConfig) {
        config = new
        policy.configure(new.trigger)
    }

    /** A result of the models. [nowMs] is when it was ready. */
    @Synchronized fun onObservation(seen: Observation, nowMs: Long, taste: Taste) {
        pace.add(seen.timeMs, nowMs)
        latest = seen
        val look = seen.look
        tasteScore = look?.let(taste::score)
        sameAsLastShot = look != null && lastShot?.let { look.similarity(it) > SAME_LOOK } == true
    }

    /**
     * Call for every frame. [ready] says whether the Sony would obey, always true in a dry run.
     * [busy] is true while someone else uses it, such as a test shot. [gemma] is its recent answer as a signal. [extra] are signals that do not come from the models.
     */
    @Synchronized fun onFrame(nowMs: Long, ready: Boolean, busy: Boolean = false, gemma: Float? = null, extra: Map<Signal, Float> = emptyMap()): Step {
        val seen = latest?.takeIf { nowMs - it.timeMs <= pace.ageLimitMs }
        // While the models lag behind there is no news. Taking that for "nobody smiles" would end the moment.
        if (seen == null && config.waitForModels)
            return Step(last.signals, last.score, last.decision.copy(fire = false), fire = false).also { last = it }

        val signals = judged((seen?.signals.orEmpty() + extra).filterKeys { it in config.active }, gemma)
        val score = config.scorer.score(signals)
        val decision = policy.onScore(nowMs, score.total, canFire = ready && !busy && !firing)
        if (decision.fire) firing = true
        val missed = decision.wanted && !ready && !firing && reportedNotReadyMs.let { it == null || nowMs - it >= NOT_READY_EVERY_MS }
        if (missed) reportedNotReadyMs = nowMs
        return Step(signals, score, decision, decision.fire, missed).also { last = it }
    }

    /**
     * Adds what Gemma and the user's ratings say. Both would find the same good picture again and
     * again, so they stay quiet until it looks different from the last shot.
     */
    private fun judged(found: Map<Signal, Float>, gemma: Float?): Map<Signal, Float> {
        val known = tasteScore
        // A picture like the disliked ones holds everything back, a smile too.
        val brake = known?.let(Taste::brake) ?: 1f
        val result = found.mapValuesTo(mutableMapOf()) { (_, value) -> value * brake }
        if (Signal.GEMMA in config.active && gemma != null) result[Signal.GEMMA] = if (sameAsLastShot) 0f else gemma * brake
        if (Signal.TASTE in config.active && known != null) result[Signal.TASTE] = if (sameAsLastShot) 0f else Taste.signal(known)
        return result
    }

    /** How the last fire sequence ended. [look] is the picture it was decided on. */
    @Synchronized fun onOutcome(outcome: Outcome, look: Look?) {
        firing = false
        when (outcome) {
            // Only now the scene is photographed. A failed shot must not use up the moment.
            Outcome.SHOT, Outcome.WOULD_TRIGGER -> {
                lastShot = look
                sameAsLastShot = look != null
            }
            Outcome.NO_FOCUS, Outcome.NO_SHUTTER -> policy.missed()
            Outcome.CONNECTION_LOST, Outcome.NOT_CONNECTED, Outcome.BUSY -> policy.interrupted()
        }
    }

    companion object {
        const val SAME_LOOK = 0.85f
        const val NOT_READY_EVERY_MS = 30_000L
    }
}
