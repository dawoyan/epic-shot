package epicshot.core

import epicshot.core.trigger.FrameThrottle
import epicshot.core.trigger.TriggerConfig
import epicshot.core.trigger.TriggerPolicy
import epicshot.core.trigger.TriggerState
import epicshot.core.trigger.analysisFps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerPolicyTest {
    private val config = TriggerConfig(
        highThreshold = 0.6f, lowThreshold = 0.3f, cooldownMs = 3000, smoothingMs = 200, leadMs = 0, warmupMs = 0, repeatMs = 0, rearmMs = 0,
    )

    /** Feeds a score curve at 10 fps and returns the times it fired. */
    private fun fires(config: TriggerConfig, untilMs: Long, score: (Long) -> Float): List<Long> {
        val policy = TriggerPolicy(config)
        return (0L..untilMs step 100).filter { policy.onScore(it, score(it)).fire }
    }

    @Test fun lostFaceDoesNotRepeatTheSameSmile() {
        // As in the first log from a real phone: a steady smile that the model loses for a moment every few seconds.
        val smile = { t: Long -> if (t % 4000 < 700) 0f else 1f }
        assertEquals(5, fires(config.copy(rearmMs = 0), 19_000, smile).size)
        assertEquals(1, fires(config.copy(rearmMs = 1500), 19_000, smile).size)
    }

    @Test fun aNewSmileFiresAgain() =
        assertEquals(2, fires(config.copy(rearmMs = 1500), 12_000) { if (it in 1000..3000 || it >= 8000) 1f else 0f }.size)

    @Test fun nothingFiresAfterTheMomentIsOver() {
        // The smoothed score is still high when the pause ends, but the smile is gone.
        val policy = TriggerPolicy(config.copy(smoothingMs = 1000, cooldownMs = 500, repeatMs = 500))
        val fired = (0L..2000L step 100).filter { policy.onScore(it, if (it < 500) 1f else 0f).fire }
        assertEquals(listOf(0L), fired)
    }

    @Test fun aMissedShotIsTriedOnceMore() {
        val policy = TriggerPolicy(config.copy(rearmMs = 1500))
        var fired = 0
        for (t in 0L..20_000L step 100) if (policy.onScore(t, 1f).fire) { fired++; policy.missed() }
        assertEquals(2, fired)
    }

    @Test fun quietSceneNeverFires() = assertEquals(emptyList<Long>(), fires(config, 20_000) { 0.2f })

    @Test fun oneFrameSpikeIsSmoothedAway() =
        assertEquals(emptyList<Long>(), fires(config, 5000) { if (it == 2000L) 1f else 0.1f })

    @Test fun staysQuietUntilScoreFallsBelowLow() {
        // High, then hovering between the thresholds, then high again: only the first one counts.
        assertEquals(1, fires(config, 20_000) { if (it in 5000..9000) 0.45f else 0.9f }.size)
        // The same with a real drop in between fires twice.
        assertEquals(2, fires(config, 20_000) { if (it in 5000..9000) 0.1f else 0.9f }.size)
    }

    @Test fun cooldownSeparatesTriggers() {
        // A peak every second would give 20 shots without the cooldown.
        val times = fires(config, 20_000) { if (it % 1000 < 500) 1f else 0f }
        assertTrue(times.size in 4..7)
        assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 3000 })
        assertTrue(fires(config.copy(cooldownMs = 500), 20_000) { if (it % 1000 < 500) 1f else 0f }.size >= 19)
    }

    @Test fun leadTimeFiresEarlierOnARisingScore() {
        val ramp = { t: Long -> ((t - 2000) / 2000f).coerceIn(0f, 1f) }
        val late = fires(config, 6000, ramp).single()
        val early = fires(config.copy(leadMs = 400), 6000, ramp).single()
        assertTrue("$early vs $late", late - early in 300..500)
    }

    @Test fun leadTimeDoesNotFireOnAFallingScore() {
        val times = fires(config.copy(leadMs = 1000), 6000) { (0.55f - it / 10_000f) }
        assertEquals(emptyList<Long>(), times)
    }

    @Test fun warmupBlocksTheFirstMoments() {
        val policy = TriggerPolicy(config.copy(warmupMs = 2000))
        assertEquals(TriggerState.WARMUP, policy.onScore(100, 1f).state)
        assertEquals(2100L, (200L..5000L step 100).first { policy.onScore(it, 1f).fire })
    }

    @Test fun heatLowersTheFrameRate() {
        assertEquals(listOf(12, 12, 6, 3, 3), (0..4).map { analysisFps(12, it) })
        assertEquals(2, analysisFps(2, 2))
    }

    @Test fun throttleKeepsTheRequestedRate() {
        val throttle = FrameThrottle()
        val accepted = (0 until 300).count { throttle.accept(it * 1000L / 30, 12) }
        assertTrue("$accepted in 10 s", accepted in 110..125)
    }
}
