package epicshot.core.decide

import epicshot.core.detect.Box
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.remote.FocusWish
import epicshot.core.score.Score
import epicshot.core.score.bestOf
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import epicshot.core.trigger.Decision
import epicshot.core.trigger.TriggerConfig
import epicshot.core.trigger.TriggerPolicy
import epicshot.core.trigger.TriggerState
import kotlin.math.hypot

data class DirectorConfig(
    val trigger: TriggerConfig,
    val active: Set<Signal>,
    /** Nice poses and views count without a smile. */
    val nice: Boolean = false,
    /** Fire before the moment when [Foresight] can be trusted. */
    val early: Boolean = false,
)

/** What the models found in one picture. */
class Observation(
    /** When the picture was taken. */
    val timeMs: Long,
    val signals: Map<Signal, Float>,
    val look: Look? = null,
    /** Where the pet is, in shares of the Sony's view. */
    val pet: Box? = null,
    /** A person or a pet is in the Sony's view. */
    val subject: Boolean = false,
    /** Smile, funny, eyes open and facing of the main person. */
    val face: List<Float> = emptyList(),
)

class Step(
    val signals: Map<Signal, Float>,
    val score: Score,
    val decision: Decision,
    /** Start a fire sequence now. [Director.onOutcome] must follow. */
    val fire: Boolean,
    /** A moment passes because the Sony is not ready. True at most once in a while. */
    val reportNotReady: Boolean = false,
    /** The Sony should hold its focus. */
    val holdFocus: Boolean = false,
    /** Fired before the moment was there. */
    val early: Boolean = false,
)

/**
 * Decides when to take a photo. It has no Android code: the service feeds it with results and
 * carries out what it says. It lives as long as a session, so changed settings do not make it
 * forget the pause or the last shot. Safe to use from several threads.
 */
class Director(config: DirectorConfig, private val foresight: Foresight = Foresight()) {
    val pace = ModelPace()
    private var config = config
    private val policy = TriggerPolicy(config.trigger)
    private var latest: Observation? = null
    private var last = Step(emptyMap(), Score(0f, emptyMap()), Decision(0f, 0f, false, TriggerState.WARMUP), false)
    private var firing = false
    private val focusWish = FocusWish()
    private var holdFocus = false
    private var reportedNotReadyMs: Long? = null

    private class Shot(val look: Look?, val pet: Box?)
    private var lastShot: Shot? = null
    private var differentSinceMs: Long? = null
    private var lastLookMs: Long? = null
    private var tasteScore: Float? = null

    /** True while the picture still looks like the last one that was photographed. */
    @get:Synchronized var sameAsLastShot = false
        private set

    @Synchronized fun configure(new: DirectorConfig) {
        config = new
        policy.configure(new.trigger)
    }

    /** A result of the models. [nowMs] is when it was ready. [learn] is false when the picture says nothing about usual scenes. */
    @Synchronized fun onObservation(seen: Observation, nowMs: Long, taste: Taste, learn: Boolean = true) {
        pace.add(seen.timeMs, nowMs)
        latest = seen
        tasteScore = seen.look?.let(taste::score)
        compare(seen)
        if (!learn) return foresight.forgetScene()
        // Not lowered after a photo, as a smile builds up the same way then.
        val brake = tasteScore?.let(Taste::brake) ?: 1f
        foresight.onSeen(
            seen.timeMs, seen.signals.filterKeys { it in config.active }.mapValues { (s, v) -> v * if (s == Signal.FACE) maxOf(brake, Taste.LEAST_SMILE) else brake },
            seen.subject, config.trigger.highThreshold,
            // Smile, funny, eyes and direction of the main face, then the taste.
            List(4) { seen.face.getOrElse(it) { 0f } } + ((tasteScore ?: 0.5f) - 0.5f),
        )
    }

    /**
     * Whether a picture with these [signals] needs a fingerprint. That model costs time, so it only
     * runs when its result can change something. [gemmaFree] means that Gemma could be asked about
     * this picture, [gemmaSaidYes] that her last answer still counts.
     */
    @Synchronized fun needsLook(timeMs: Long, signals: Map<Signal, Float>, taste: Taste, gemmaFree: Boolean, gemmaSaidYes: Boolean): Boolean {
        val strongest = signals.filterKeys { it in config.active }.maxOfOrNull { it.value } ?: 0f
        val lingering = maxOf(signals[Signal.PET] ?: 0f, signals[Signal.PEOPLE] ?: 0f)
        val needed = gemmaSaidYes ||
            // After a photo, only to notice that the scene has changed.
            gemmaFree && (!sameAsLastShot || lastLookMs.let { it == null || timeMs - it >= COMPARE_EVERY_MS }) ||
            taste.ready && (config.nice || strongest >= WORTH_JUDGING) ||
            lastShot?.look != null && lingering >= WORTH_JUDGING
        if (needed) lastLookMs = timeMs
        return needed
    }

    /** Whether Gemma should be asked about a picture. [mayRun] is false when the phone is hot or its battery low. */
    @Synchronized fun askGemma(anybodySeen: Boolean, mayRun: Boolean) = mayRun && (anybodySeen || config.nice) && !sameAsLastShot

    /** One picture that looks different can be a mistake of the models, so it has to last. */
    private fun compare(seen: Observation) {
        when (alike(seen, lastShot ?: return)) {
            true -> { sameAsLastShot = true; differentSinceMs = null }
            false -> {
                val since = differentSinceMs ?: seen.timeMs.also { differentSinceMs = it }
                if (seen.timeMs - since >= DIFFERENT_MS) sameAsLastShot = false
            }
            null -> {}
        }
    }

    /** Null when it cannot be told. A pet that moved within the same room hardly changes the fingerprint. */
    private fun alike(seen: Observation, shot: Shot): Boolean? {
        val moved = if (seen.pet != null && shot.pet != null)
            hypot(seen.pet.centerX - shot.pet.centerX, seen.pet.centerY - shot.pet.centerY) > PET_MOVED else null
        if (moved == true) return false
        if (seen.look != null && shot.look != null) return seen.look.similarity(shot.look) > SAME_LOOK
        return if (shot.look == null && moved == false) true else null
    }

    /**
     * Call for every frame. [ready] says whether the Sony would obey, always true in a dry run.
     * [busy] is true while someone else uses it, such as a test shot. [gemma] is its recent answer as a signal.
     * [mayHoldFocus] is false when that is switched off or not a good idea now. [mayPrepare] allows it only shortly before an expected moment.
     */
    @Synchronized fun onFrame(
        nowMs: Long, ready: Boolean, busy: Boolean = false, gemma: Float? = null, mayHoldFocus: Boolean = false,
        mayPrepare: Boolean = false,
    ): Step {
        val seen = latest?.takeIf { nowMs - it.timeMs <= pace.ageLimitMs }
        // Not touched during a sequence, which needs the held button and releases it itself.
        if (!firing) holdFocus = focusWish.update(nowMs, mayHoldFocus || mayPrepare && config.early && foresight.shouldPrepare(nowMs), seen?.subject == true, last.decision.state == TriggerState.ARMED)
        // While the models lag behind there is no news. Taking that for "nobody smiles" would end the moment.
        if (seen == null)
            return Step(last.signals, last.score, last.decision.copy(fire = false), fire = false, holdFocus = holdFocus).also { last = it }

        val signals = judged(seen.signals.filterKeys { it in config.active }, gemma)
        val score = bestOf(signals)
        val expected = config.early && seen.subject && foresight.shouldFire(nowMs)
        val decision = policy.onScore(nowMs, score.total, canFire = ready && !busy && !firing, expected)
        if (decision.fire) firing = true
        val missed = decision.wanted && !ready && !firing && reportedNotReadyMs.let { it == null || nowMs - it >= NOT_READY_EVERY_MS }
        if (missed) reportedNotReadyMs = nowMs
        return Step(signals, score, decision, decision.fire, missed, holdFocus, early = decision.fire && score.total < config.trigger.highThreshold && expected).also { last = it }
    }

    /**
     * Adds what Gemma and the user's ratings say. Both would find the same good picture again and
     * again, so they stay quiet until it looks different from the last shot.
     */
    private fun judged(found: Map<Signal, Float>, gemma: Float?): Map<Signal, Float> {
        val known = tasteScore
        // A picture like the disliked ones holds everything back, a smile a little.
        val brake = known?.let(Taste::brake) ?: 1f
        val result = found.mapValuesTo(mutableMapOf()) { (signal, value) ->
            // A sleeping pet or a group that stays as it is needs one photo. A new smile may still fire.
            if (sameAsLastShot && (signal == Signal.PET || signal == Signal.PEOPLE)) 0f
            // A clear smile must survive.
            else value * if (signal == Signal.FACE) maxOf(brake, Taste.LEAST_SMILE) else brake
        }
        if (Signal.GEMMA in config.active && gemma != null) result[Signal.GEMMA] = if (sameAsLastShot) 0f else gemma * brake
        if (Signal.TASTE in config.active && known != null) result[Signal.TASTE] = if (sameAsLastShot) 0f else Taste.signal(known)
        return result
    }

    /** How the last fire sequence ended. [look] and [pet] are from the picture it was decided on. */
    @Synchronized fun onOutcome(outcome: Outcome, look: Look?, pet: Box? = null) {
        firing = false
        when (outcome) {
            // Only now the scene is photographed. A failed shot must not use up the moment.
            Outcome.SHOT, Outcome.WOULD_TRIGGER -> {
                lastShot = Shot(look, pet)
                sameAsLastShot = look != null || pet != null
                differentSinceMs = null
            }
            Outcome.NO_FOCUS, Outcome.NO_SHUTTER -> policy.missed()
            Outcome.CONNECTION_LOST, Outcome.NOT_CONNECTED, Outcome.BUSY -> policy.interrupted()
        }
    }

    companion object {
        const val SAME_LOOK = 0.85f
        // Start values
        private const val DIFFERENT_MS = 1000L
        private const val COMPARE_EVERY_MS = 500L
        /** A weaker signal is far from firing, so neither taste nor the last shot matter for it. */
        private const val WORTH_JUDGING = 0.2f
        private const val PET_MOVED = 0.25f
        const val NOT_READY_EVERY_MS = 30_000L
    }
}
