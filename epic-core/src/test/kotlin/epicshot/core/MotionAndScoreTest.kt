package epicshot.core

import epicshot.core.detect.LumaFrame
import epicshot.core.detect.MotionDetector
import epicshot.core.detect.Signal
import epicshot.core.score.BestOfScorer
import epicshot.core.score.EpicScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionAndScoreTest {
    private val w = 40
    private val h = 30

    /** A textured background with a bright square whose left edge is at [x]. */
    private fun scene(t: Long, x: Int?, brightness: Float = 0f) = LumaFrame(t, w, h, FloatArray(w * h) { i ->
        val col = i % w
        val row = i / w
        val inSquare = x != null && col in x until x + 10 && row in 10 until 20
        (if (inSquare) 200f else 60f + (i * 7 % 20)) + brightness
    })

    private fun run(frames: Sequence<LumaFrame>) = MotionDetector().let { d -> frames.map { d.analyze(it) }.toList() }

    @Test fun stillSceneHasNoMotion() {
        val out = run((0..40).asSequence().map { scene(it * 80L, 5) })
        assertTrue(out.all { it[Signal.MOTION] == 0f && it[Signal.BURST] == 0f })
    }

    @Test fun exposureChangeIsNotMotion() {
        val out = run((0..40).asSequence().map { scene(it * 80L, 5, brightness = it * 1.5f + if (it > 20) 30f else 0f) })
        assertTrue(out.all { it.getValue(Signal.MOTION) == 0f })
    }

    @Test fun suddenStartAndStopAreBursts() {
        val out = run((0..100).asSequence().map { i -> scene(i * 80L, if (i in 40..70) (i * 5) % 30 else 5) })
        assertTrue(out[39].getValue(Signal.BURST) == 0f)
        assertTrue(out.subList(40, 47).maxOf { it.getValue(Signal.BURST) } > 0.5f)
        assertTrue(out[69].getValue(Signal.BURST) < 0.3f)
        assertTrue(out.subList(71, 78).maxOf { it.getValue(Signal.BURST) } > 0.5f)
    }

    @Test fun motionDoesNotDependMuchOnFrameRate() {
        fun level(step: Long) = run((0L..4000L step step).asSequence().map { t -> scene(t, (t / 40 % 30).toInt()) })
            .drop(5).map { it.getValue(Signal.MOTION) }.average()
        assertEquals(level(66), level(130), 0.25)
    }

    @Test fun gapInFramesStartsOver() {
        val d = MotionDetector()
        d.analyze(scene(0, 0))
        assertEquals(0f, d.analyze(scene(5000, 25)).getValue(Signal.MOTION))
    }

    @Test fun scoreIsWeightedAndNormalised() {
        val scorer = EpicScorer(mapOf(Signal.MOTION to 3f, Signal.BURST to 1f))
        assertEquals(1f, scorer.score(mapOf(Signal.MOTION to 1f, Signal.BURST to 1f)).total, 1e-5f)
        val s = scorer.score(mapOf(Signal.MOTION to 0.5f, Signal.BURST to 0f))
        assertEquals(0.375f, s.total, 1e-5f)
        assertEquals(s.total, s.parts.values.sum(), 1e-5f)
        assertEquals(0.75f, scorer.score(mapOf(Signal.MOTION to 9f, Signal.BURST to -1f)).total, 1e-5f)
    }

    @Test fun missingSignalsAreLeftOut() {
        val scorer = EpicScorer(mapOf(Signal.MOTION to 1f, Signal.FACE to 1f))
        assertEquals(0.8f, scorer.score(mapOf(Signal.MOTION to 0.8f)).total, 1e-5f)
        assertEquals(0.4f, scorer.score(mapOf(Signal.MOTION to 0.8f, Signal.FACE to 0f)).total, 1e-5f)
        assertEquals(0.8f, scorer.score(mapOf(Signal.MOTION to 0.8f, Signal.FACE to Float.NaN)).total, 1e-5f)
        assertEquals(0f, scorer.score(emptyMap()).total)
    }

    @Test fun bestOfIgnoresMotionAndNeedsOnlyOne() {
        val scorer = BestOfScorer(setOf(Signal.FACE, Signal.PET))
        assertEquals(0f, scorer.score(mapOf(Signal.MOTION to 1f, Signal.BURST to 1f)).total)
        assertEquals(0.9f, scorer.score(mapOf(Signal.MOTION to 1f, Signal.FACE to 0.1f, Signal.PET to 0.9f)).total)
        assertEquals(mapOf(Signal.FACE to 0.8f), scorer.score(mapOf(Signal.FACE to 0.8f)).parts)
    }

    @Test fun zeroWeightsGiveZero() {
        assertEquals(0f, EpicScorer(mapOf(Signal.MOTION to 0f)).score(mapOf(Signal.MOTION to 1f)).total)
        val onlyBurst = EpicScorer(mapOf(Signal.MOTION to 0f, Signal.BURST to 1f))
        assertEquals(setOf(Signal.BURST), onlyBurst.score(mapOf(Signal.MOTION to 1f, Signal.BURST to 0f)).parts.keys)
    }
}
