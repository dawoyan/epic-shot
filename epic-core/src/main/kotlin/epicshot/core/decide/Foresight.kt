package epicshot.core.decide

import epicshot.core.detect.Signal
import kotlin.math.abs
import kotlin.math.exp

/** What happened shortly before a rated picture, and whether the user liked it. */
class RunUp(val values: FloatArray, val liked: Boolean)

data class Outlook(
    /** How likely a good moment is when the Sony's shutter would open, 0..1. Null while there is one already, or nothing to go by. */
    val chance: Float? = null,
    /** How often it announced a good moment lately, and how often one came. */
    val announced: Int = 0,
    val right: Int = 0,
    /** It was right often enough to fire early. */
    val trusted: Boolean = false,
)

/**
 * Learns how good moments build up, to fire before they are there. After each picture it guesses
 * whether the score will be high enough one shutter delay later, waits, and learns from what really
 * came. That needs no ratings. What the user likes or not then counts on top.
 *
 * It is a small logistic regression, so it runs in no time and needs no model file. It may only
 * fire after its announcements proved right, and loses that right when they do not. Thread safe.
 */
class Foresight {
    private class Moment(val timeMs: Long, val signals: FloatArray, val score: Float, val values: FloatArray)

    private var weights = FloatArray(SIZE).also { it[0] = NOTHING_KNOWN }
    private val results = ArrayDeque<Boolean>()
    private val past = ArrayDeque<Moment>()
    private var learnedUntilMs = Long.MIN_VALUE
    private var announcedMs: Long? = null
    /** Announced already. The next time only after this build-up is over. */
    private var quiet = false
    private var lessons = 0

    /** From the command to the Sony's shutter. */
    @get:Synchronized @set:Synchronized var delayMs = USUAL_SHUTTER_MS
    /** Rated pictures, repeated now and then so that they are not forgotten. */
    @Volatile var rated: List<RunUp> = emptyList()
    /** Early photos that the user disliked. They count as wrong. */
    @Volatile var regretted = 0

    @get:Synchronized var outlook = Outlook()
        private set

    /** One look at the scene. [limit] is the score that fires. [extra] is anything else between -1 and 1, always in the same order. */
    @Synchronized fun onSeen(timeMs: Long, signals: Map<Signal, Float>, subject: Boolean, limit: Float, extra: List<Float> = emptyList()) {
        if (past.lastOrNull()?.let { timeMs <= it.timeMs || timeMs - it.timeMs > GAP_MS } == true) forgetScene()
        val now = FloatArray(SEEN.size) { signals[SEEN[it]] ?: 0f }
        val score = now.max()
        val values = values(timeMs, now, score, extra)
        past.addLast(Moment(timeMs, now, score, values))
        learn(timeMs, limit)
        while (timeMs - past.first().timeMs > delayMs + WINDOW_MS + SLOW_MS) past.removeFirst()

        val chance = if (score >= limit || !subject) null else chance(values)
        val since = announcedMs
        if (since != null) {
            if (timeMs >= since + delayMs + WINDOW_MS) {
                results.addLast(cameTrue(since, limit))
                if (results.size > REMEMBERED) results.removeFirst()
                announcedMs = null
            }
        } else if (quiet) {
            // A moment that lasts is over only when it has been bad for a while.
            if (chance != null && chance < CALM) quiet = false
        } else if (chance != null && chance >= SURE) {
            announcedMs = timeMs
            quiet = true
        }
        val right = results.count { it }
        outlook = Outlook(chance, results.size, right, results.size >= NEEDED && right >= (results.size + regretted) * RIGHT_SHARE)
    }

    /** A good moment was announced just now and the announcements can be trusted. */
    @Synchronized fun shouldFire(nowMs: Long) = outlook.trusted && announcedMs.let { it != null && nowMs - it <= VALID_MS }

    /** Worth getting ready for, such as with the focus. */
    @Synchronized fun shouldPrepare(nowMs: Long) =
        outlook.trusted && past.lastOrNull().let { it != null && nowMs - it.timeMs <= GAP_MS } && (announcedMs != null || (outlook.chance ?: 0f) >= LIKELY)

    /** What the scene was like one shutter delay before [atMs], or null when that is not known. */
    @Synchronized fun runUpTo(atMs: Long): FloatArray? =
        past.minByOrNull { abs(it.timeMs - (atMs - delayMs)) }?.takeIf { abs(it.timeMs - (atMs - delayMs)) <= WINDOW_MS }?.values

    /** The pictures in between are missing or show something else. */
    @Synchronized fun forgetScene() {
        past.clear()
        announcedMs = null
        quiet = false
        outlook = outlook.copy(chance = null)
    }

    @Synchronized fun forgetAll() {
        forgetScene()
        weights = FloatArray(SIZE).also { it[0] = NOTHING_KNOWN }
        results.clear()
        rated = emptyList()
        regretted = 0
        outlook = Outlook()
    }

    @Synchronized fun save(): String = "$VERSION;" + results.joinToString("") { if (it) "1" else "0" } + ";" + weights.joinToString(" ")

    /** Does nothing with a text it does not understand. */
    @Synchronized fun load(text: String) {
        val parts = text.trim().split(";")
        val read = parts.getOrNull(2)?.split(" ")?.mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
        if (parts[0] != VERSION || read?.size != SIZE) return
        weights = read.toFloatArray()
        results.clear()
        parts[1].forEach { results += it == '1' }
        val right = results.count { it }
        outlook = Outlook(null, results.size, right, results.size >= NEEDED && right >= (results.size + regretted) * RIGHT_SHARE)
    }

    private fun cameTrue(sinceMs: Long, limit: Float) =
        past.any { it.timeMs in sinceMs + delayMs - WINDOW_MS..sinceMs + delayMs + WINDOW_MS && it.score >= limit }

    /** From everything whose outcome is known by now. */
    private fun learn(nowMs: Long, limit: Float) {
        for (m in past) {
            if (m.timeMs <= learnedUntilMs) continue
            if (m.timeMs + delayMs + WINDOW_MS > nowMs) break
            learnedUntilMs = m.timeMs
            // When it is good already, there is nothing to foresee.
            if (m.score >= limit) continue
            step(m.values, cameTrue(m.timeMs, limit))
            val all = rated
            if (all.isNotEmpty() && ++lessons % EVERY == 0) all[lessons / EVERY % all.size].takeIf { it.values.size == SIZE }?.let { step(it.values, it.liked) }
        }
    }

    private fun step(values: FloatArray, good: Boolean) {
        val error = (if (good) 1f else 0f) - chance(values)
        for (i in weights.indices) weights[i] += RATE * (error * values[i] - (if (i == 0) 0f else FADE * weights[i]))
    }

    private fun chance(values: FloatArray): Float {
        var sum = 0f
        for (i in weights.indices) sum += weights[i] * values[i]
        return 1 / (1 + exp(-sum))
    }

    /** For each signal how strong it is and how it changed. */
    private fun values(timeMs: Long, now: FloatArray, score: Float, extra: List<Float>): FloatArray {
        val result = FloatArray(SIZE)
        result[0] = 1f
        fun mean(fromMs: Long, toMs: Long, pick: (Moment) -> Float): Float? {
            var sum = 0f
            var n = 0
            for (m in past) if (m.timeMs in fromMs..toMs) { sum += pick(m); n++ }
            return if (n == 0) null else sum / n
        }
        var fastest = 0f
        for (s in SEEN.indices) {
            val recent = mean(timeMs - STEADY_MS, timeMs) { it.signals[s] }
            val level = if (recent == null) now[s] else (recent + now[s]) / 2
            val fast = level - (mean(timeMs - FAST_MS - STEADY_MS, timeMs - FAST_MS) { it.signals[s] } ?: level)
            val slow = level - (mean(timeMs - SLOW_MS, timeMs - SLOW_MS + 2 * STEADY_MS) { it.signals[s] } ?: level)
            result[1 + 3 * s] = level
            result[2 + 3 * s] = 2 * fast
            result[3 + 3 * s] = slow
            fastest = maxOf(fastest, fast)
        }
        val at = 1 + 3 * SEEN.size
        result[at] = score * score
        // Something half there that still grows is what a build-up looks like.
        result[at + 1] = 4 * score * fastest
        for (i in 0 until EXTRA) result[at + 2 + i] = extra.getOrElse(i) { 0f }.coerceIn(-1f, 1f)
        return result
    }

    companion object {
        /** What the fast detectors see. Gemma answers too late to help here. */
        val SEEN = listOf(Signal.FACE, Signal.FUNNY, Signal.POSE, Signal.PET, Signal.PEOPLE)
        const val EXTRA = 5
        private val SIZE = 1 + 3 * SEEN.size + 2 + EXTRA
        private const val VERSION = "1"
        // Start values
        /** Announces a moment from this chance on. */
        const val SURE = 0.6f
        const val LIKELY = 0.35f
        private const val CALM = 0.3f
        /** It has to announce this many, and this share must have come true. */
        const val NEEDED = 20
        const val RIGHT_SHARE = 0.75f
        const val REMEMBERED = 50
        private const val VALID_MS = 300L
        /** The moment may come this much sooner or later. */
        const val WINDOW_MS = 300L
        private const val GAP_MS = 1000L
        private const val STEADY_MS = 150L
        private const val FAST_MS = 400L
        private const val SLOW_MS = 1500L
        private const val RATE = 0.05f
        private const val FADE = 0.0005f
        private const val EVERY = 10
        /** Good moments are rare, so at first it expects none. */
        private const val NOTHING_KNOWN = -3f
    }
}
