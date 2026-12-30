package epicshot.core

import epicshot.core.decide.Director
import epicshot.core.decide.DirectorConfig
import epicshot.core.decide.Foresight
import epicshot.core.decide.Observation
import epicshot.core.decide.Recent
import epicshot.core.decide.Step
import epicshot.core.detect.Box
import epicshot.core.detect.PetScorer
import epicshot.core.detect.SeenObject
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import epicshot.core.trigger.Amount
import epicshot.core.trigger.TriggerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val ACTIVE = setOf(Signal.FACE, Signal.POSE, Signal.PEOPLE, Signal.PET, Signal.GEMMA, Signal.TASTE)
fun directorConfig(trigger: TriggerConfig = Amount.NORMAL.trigger) = DirectorConfig(trigger, ACTIVE)

/** Runs a session at 10 frames per second with a pretend clock. */
class Session(config: DirectorConfig = directorConfig(), private val modelMs: Long = 100, private val taste: Taste = Taste(emptyList(), emptyList()),
    private val mayHoldFocus: Boolean = false, foresight: Foresight = Foresight(),
) {
    var holding = false
    val director = Director(config, foresight)
    var now = 0L
    var ready = true
    var gemma: Float? = null
    val fires = mutableListOf<Long>()
    val reports = mutableListOf<Long>()
    /** What the Sony answers, and after how long. */
    var outcome = Outcome.WOULD_TRIGGER
    var outcomeMs = 1000L

    private var pending: Pair<Long, Observation>? = null
    private var answer: Pair<Long, Observation>? = null

    fun run(ms: Long, seen: (Long) -> Observation?): Session {
        val end = now + ms
        while (now < end) {
            now += 100
            pending?.takeIf { now >= it.first }?.let { director.onObservation(it.second, now, taste); pending = null }
            if (pending == null) seen(now)?.let { pending = now + modelMs to it }
            answer?.takeIf { now >= it.first }?.let { answer = null; director.onOutcome(outcome, it.second.look, it.second.pet) }
            val step: Step = director.onFrame(now, ready, gemma = gemma, mayHoldFocus = mayHoldFocus)
            holding = step.holdFocus
            if (step.reportNotReady) reports += now
            if (step.fire) {
                check(answer == null) { "two sequences at once" }
                fires += now
                answer = now + outcomeMs to seen(now)!!
            }
        }
        return this
    }
}

fun face(value: Float) = { t: Long -> Observation(t, mapOf(Signal.FACE to value)) }

class DirectorTest {
    @Test fun aSmileGivesOnePhoto() {
        val s = Session().run(3000, face(0f)).run(5000, face(1f)).run(5000, face(0f))
        assertEquals(1, s.fires.size)
    }

    @Test fun aChangedSettingKeepsThePause() {
        val s = Session().run(3000, face(0f)).run(2000, face(1f)).run(2000, face(0f))
        s.director.configure(directorConfig(Amount.NORMAL.trigger.copy(highThreshold = 0.5f)))
        s.run(2000, face(1f))
        assertEquals("still in the pause", 1, s.fires.size)
        s.run(5000, face(1f))
        assertEquals("a new smile after the pause", 2, s.fires.size)
        assertTrue(s.fires[1] - s.fires[0] >= 8000)
    }

    @Test fun missedFocusOrShutterIsTriedOnceMore() {
        for (outcome in listOf(Outcome.NO_FOCUS, Outcome.NO_SHUTTER)) {
            val s = Session(directorConfig(Amount.FEWER.trigger)).also { it.outcome = outcome; it.outcomeMs = 2000 }
            s.run(3000, face(0f)).run(40_000, face(1f))
            assertEquals("$outcome", 2, s.fires.size)
            assertTrue("no pause before the second try", s.fires[1] - s.fires[0] < 3000)
        }
    }

    @Test fun missedShotOfAnEndedMomentIsNotRepeated() {
        val s = Session().also { it.outcome = Outcome.NO_FOCUS; it.outcomeMs = 2000 }
        s.run(3000, face(0f)).run(1000, face(1f)).run(10_000, face(0f))
        assertEquals(1, s.fires.size)
    }

    @Test fun lostConnectionAllowsANewShotButNotForever() {
        val s = Session(directorConfig(Amount.FEWER.trigger)).also { it.outcome = Outcome.CONNECTION_LOST; it.outcomeMs = 600 }
        s.run(3000, face(0f)).run(500, face(1f))
        assertEquals(1, s.fires.size)
        s.ready = false
        s.run(3000, face(1f))
        assertEquals("not while it is away", 1, s.fires.size)
        s.ready = true
        s.run(500, face(1f))
        assertEquals("the moment is still there", 2, s.fires.size)
        s.run(60_000, face(1f))
        assertEquals("no endless loop", 4, s.fires.size)
    }

    @Test fun aCameraThatIsNotReadyUsesNothingUp() {
        val s = Session().also { it.ready = false }
        s.run(3000, face(0f)).run(65_000, face(1f))
        assertEquals(emptyList<Long>(), s.fires)
        assertEquals("one line per 30 seconds", 3, s.reports.size)
        s.ready = true
        s.run(200, face(1f))
        assertEquals("fires at once, without a pause", 1, s.fires.size)
    }

    @Test fun onlyATakenPhotoCountsAsPhotographed() {
        val look = Look(floatArrayOf(1f, 0f), null)
        val d = Director(directorConfig())
        fun same(outcome: Outcome): Boolean {
            d.onOutcome(outcome, look)
            d.onObservation(Observation(1000, emptyMap(), look), 1100, Taste(emptyList(), emptyList()))
            return d.sameAsLastShot
        }
        for (o in listOf(Outcome.NO_FOCUS, Outcome.NO_SHUTTER, Outcome.CONNECTION_LOST, Outcome.NOT_CONNECTED, Outcome.BUSY)) assertFalse("$o", same(o))
        assertTrue(same(Outcome.SHOT))
    }

    @Test fun slowModelsCanStillFire() {
        val s = Session(modelMs = 900).run(6000, face(0f)).run(5000, face(1f))
        assertEquals(900L, s.director.pace.medianMs)
        assertEquals(2000L, s.director.pace.ageLimitMs)
        assertFalse(s.director.pace.tooSlow)
        assertEquals(1, s.fires.size)
    }

    @Test fun fastPhonesKeepTheShortLimit() {
        val s = Session(modelMs = 100).run(5000, face(0f))
        assertEquals(700L, s.director.pace.ageLimitMs)
        assertEquals(5f, s.director.pace.perSecond(s.now), 5.1f)
    }

    @Test fun aHopelesslySlowPhoneIsReported() {
        val s = Session(modelMs = 2500).run(20_000, face(1f))
        assertTrue(s.director.pace.tooSlow)
        assertEquals(emptyList<Long>(), s.fires)
    }

    @Test fun otherDetectorsDoNotWaitForGemma() {
        val s = Session().also { it.gemma = null } // It never answers.
        assertEquals(1, s.run(3000, face(0f)).run(3000, face(1f)).fires.size)
    }

    @Test fun neutralGroupNeverFiresInAnyPreset() {
        for (amount in Amount.entries) {
            val s = Session(directorConfig(amount.trigger))
            // They come into view again and again, so the trend rises quickly each time.
            s.run(60_000) { t -> Observation(t, if (t % 5000 < 2500) mapOf(Signal.PEOPLE to 0.35f, Signal.FACE to 0f) else emptyMap()) }
            assertEquals("$amount", emptyList<Long>(), s.fires)
        }
    }

    @Test fun aSleepingPetGivesOnePhotoUntilItMoves() {
        val frame = Box(0f, 0f, 1f, 1f)
        val room = Look(floatArrayOf(1f, 0.2f, 0.1f), null) // The same room looks the same wherever the cat lies.
        val scorer = PetScorer()
        fun cat(x: Float) = { t: Long ->
            // The models lose it for a moment now and then.
            val pets = if (t % 9000 < 300) emptyList() else listOf(SeenObject("cat", 0.8f, Box(x - 0.2f, 0.4f, x + 0.2f, 0.8f)))
            val value = scorer.score(t, pets, frame)
            Observation(t, if (value == null) emptyMap() else mapOf(Signal.PET to value), room, scorer.bestBox)
        }
        for (amount in Amount.entries) {
            val s = Session(directorConfig(amount.trigger)).run(120_000, cat(0.3f))
            assertEquals("$amount", 1, s.fires.size)
            s.run(20_000, cat(0.7f))
            assertEquals("$amount, another place", 2, s.fires.size)
        }
    }

    @Test fun aNewSmileFiresInAnUnchangedScene() {
        val look = Look(floatArrayOf(1f, 0f), null)
        fun seen(face: Float) = { t: Long -> Observation(t, mapOf(Signal.PEOPLE to 1f, Signal.FACE to face), look) }
        val s = Session().run(30_000, seen(0f))
        assertEquals(1, s.fires.size)
        assertEquals(2, s.run(3000, seen(1f)).fires.size)
    }

    @Test fun aClearSmileSurvivesDislikedPictures() {
        val bad = Look(floatArrayOf(1f, 0f), null)
        val good = Look(floatArrayOf(0f, 1f), null)
        val taste = Taste(List(5) { good }, List(20) { bad })
        val smile = { t: Long -> Observation(t, mapOf(Signal.FACE to 1f, Signal.POSE to 1f), bad) }
        val s = Session(directorConfig(), taste = taste)
        val d = s.director
        d.onObservation(smile(100), 150, taste)
        val signals = d.onFrame(200, true).signals
        assertEquals(Taste.LEAST_SMILE, signals[Signal.FACE]!!, 1e-4f)
        assertTrue("never below half", Taste.LEAST_SMILE >= 0.5f)
        s.run(3000) { Observation(it, mapOf(Signal.FACE to 0f), bad) }.run(2000, smile)
        assertEquals("still a photo with Normal", 1, s.fires.size)
        // A pet or a group may be held back completely.
        d.onObservation(Observation(100_000, mapOf(Signal.PEOPLE to 1f), bad), 100_050, taste)
        assertTrue(d.onFrame(100_100, true).signals[Signal.PEOPLE]!! < 0.2f)
    }

    @Test fun onlyTheLastSecondsAreRemembered() {
        val recent = Recent<Long>()
        var made = 0
        for (t in 0L..600_000 step 100) recent.offer(t) { made++; t }
        val kept = recent.last(600_000)
        assertTrue("${kept.size}", kept.size in 9..12)
        assertTrue(kept.all { 600_000 - it.first <= 5000 })
        assertTrue("about two per second", made in 1150..1300)
        assertTrue(recent.last(610_000).isEmpty())
    }
}
