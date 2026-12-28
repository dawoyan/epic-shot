package epicshot.core.detect

import kotlin.math.abs
import kotlin.math.min

/**
 * Frame-difference motion energy and sudden changes in its trend.
 *
 * MOTION is the share of the picture that changed, scaled so that [fullScaleFraction] counts as 1.
 * The average brightness change is subtracted first, so the phone's auto exposure is not motion.
 * BURST is how far the recent motion differs from its longer baseline, in either direction, so a
 * sudden start and a sudden stop both count.
 */
class MotionDetector(
    private val pixelThreshold: Float = 12f,
    private val fullScaleFraction: Float = 0.15f,
    private val compareMs: Long = 130,
    private val shortMs: Long = 300,
    private val longMs: Long = 2000,
    private val burstFullScale: Float = 0.5f,
) : Detector<LumaFrame> {

    override val signals = setOf(Signal.MOTION, Signal.BURST)

    private val frames = ArrayDeque<LumaFrame>()
    private val history = ArrayDeque<Pair<Long, Float>>()

    override fun reset() {
        frames.clear()
        history.clear()
    }

    override fun analyze(frame: LumaFrame): Map<Signal, Float> {
        val last = frames.lastOrNull()
        if (last != null && (last.width != frame.width || last.height != frame.height || frame.timeMs - last.timeMs > MAX_GAP_MS))
            reset()

        // Compare with a frame of a fixed age, so the result does not depend on the frame rate.
        while (frames.size >= 2 && frame.timeMs - frames[1].timeMs >= compareMs) frames.removeFirst()
        val motion = frames.firstOrNull()?.let { energy(it, frame) } ?: 0f
        frames.addLast(frame)

        history.addLast(frame.timeMs to motion)
        while (history.isNotEmpty() && frame.timeMs - history.first().first > longMs) history.removeFirst()
        return mapOf(Signal.MOTION to motion, Signal.BURST to burst(frame.timeMs))
    }

    private fun energy(old: LumaFrame, new: LumaFrame): Float {
        var sum = 0f
        for (i in new.luma.indices) sum += new.luma[i] - old.luma[i]
        val brightnessShift = sum / new.luma.size
        var changed = 0
        for (i in new.luma.indices)
            if (abs(new.luma[i] - old.luma[i] - brightnessShift) > pixelThreshold) changed++
        return min(1f, changed.toFloat() / new.luma.size / fullScaleFraction)
    }

    private fun burst(now: Long): Float {
        val (recent, baseline) = history.partition { now - it.first <= shortMs }
        // Without enough baseline every start would look like a sudden change.
        if (baseline.isEmpty() || now - baseline.first().first < longMs / 2) return 0f
        val change = abs(recent.map { it.second }.average() - baseline.map { it.second }.average())
        return min(1f, change.toFloat() / burstFullScale)
    }

    private companion object {
        const val MAX_GAP_MS = 1500L
    }
}
