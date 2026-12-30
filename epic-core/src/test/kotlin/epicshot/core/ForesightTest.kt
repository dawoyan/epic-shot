package epicshot.core

import epicshot.core.decide.Foresight
import epicshot.core.decide.Observation
import epicshot.core.decide.RunUp
import epicshot.core.detect.Signal
import epicshot.core.trigger.Amount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Made-up people. They show that the learning works, not how good it is with real ones. */
class ForesightTest {
    private val limit = Amount.NORMAL.trigger.highThreshold

    /** Smiles that grow for [riseMs], and in between ones that stop at a third. */
    private class Smiles(seed: Int, private val riseMs: Int = 1800, private val halfOnes: Boolean = true) {
        private val random = Random(seed)
        private val plan = ArrayDeque<Float>()
        val starts = mutableListOf<Int>()
        var n = 0
        fun next(): Float {
            if (plan.isEmpty()) {
                val rise = riseMs / 100 + random.nextInt(-3, 4)
                val real = !halfOnes || random.nextBoolean()
                repeat(random.nextInt(30, 80)) { plan += 0f }
                if (real) starts += n + plan.size
                val top = if (real) 1f else 0.3f
                repeat(rise) { plan += top * (it + 1) / rise }
                repeat(random.nextInt(10, 30)) { plan += top }
                repeat(5) { plan += top * (4 - it) / 5 }
            }
            n++
            return (plan.removeFirst() + random.nextFloat() * 0.08f - 0.04f).coerceIn(0f, 1f)
        }
    }

    private fun Foresight.watch(smiles: Smiles, from: Long, count: Int): Long {
        var t = from
        repeat(count) { t += 100; onSeen(t, mapOf(Signal.FACE to smiles.next()), true, limit) }
        return t
    }

    @Test fun learnsSmilesThatGrow() {
        val f = Foresight()
        f.watch(Smiles(1), 0, 20_000)
        println("foresight: ${f.outlook}")
        assertTrue("${f.outlook}", f.outlook.trusted)
    }

    @Test fun neverTrustedWhenNothingAnnouncesTheMoment() {
        val random = Random(3)
        val f = Foresight()
        var t = 0L
        var smile = 0
        repeat(20_000) {
            t += 100
            if (smile == 0 && random.nextInt(80) == 0) smile = 15
            f.onSeen(t, mapOf(Signal.FACE to if (smile > 0) { smile--; 1f } else random.nextFloat() * 0.1f), true, limit)
            assertFalse(f.shouldFire(t))
        }
        assertFalse(f.outlook.trusted)
    }

    @Test fun losesTheTrustWhenPeopleChange() {
        val f = Foresight()
        var t = f.watch(Smiles(1), 0, 20_000)
        assertTrue(f.outlook.trusted)
        // From now on every smile stops halfway.
        val random = Random(2)
        var lost = false
        repeat(200) {
            for (i in 0 until 60) {
                t += 100
                f.onSeen(t, mapOf(Signal.FACE to (if (i in 30..45) 0.4f * (i - 30) / 15 else 0f) + random.nextFloat() * 0.05f), true, limit)
            }
            if (!f.outlook.trusted || f.outlook.chance!! < Foresight.SURE) lost = true
        }
        assertTrue(lost)
        val before = f.outlook.right
        repeat(60) { i -> t += 100; f.onSeen(t, mapOf(Signal.FACE to 0.4f * i / 60), true, limit) }
        assertFalse("no longer announces them", f.shouldFire(t))
        assertTrue(f.outlook.right <= before + 1)
    }

    @Test fun firesOnceAndEarlier() {
        fun leads(early: Boolean): Pair<List<Long>, Int> {
            val f = Foresight()
            f.watch(Smiles(1), 0, 20_000)
            val smiles = Smiles(9)
            val values = ArrayList<Float>()
            val s = Session(directorConfig().copy(early = early), modelMs = 100, foresight = f)
            // The old scene is far away in time.
            s.now = 10_000_000
            var last = 0L
            s.run(600_000) { t ->
                if (t != last) { last = t; values += smiles.next() }
                Observation(t, mapOf(Signal.FACE to values.last()), subject = true)
            }
            val peaks = smiles.starts.map { 10_000_000 + it * 100L + 1800 }
            return s.fires.mapNotNull { fire -> peaks.map { it - fire }.filter { it in -2500..2500 }.minByOrNull(Math::abs) } to s.fires.size
        }
        val (usual, usualCount) = leads(false)
        val (early, earlyCount) = leads(true)
        println("foresight: ms before the full smile, usual ${usual.average()} of $usualCount, early ${early.average()} of $earlyCount")
        assertTrue("sooner", early.average() >= usual.average() + 300)
        assertTrue("not many more photos", earlyCount <= usualCount * 1.35)
        assertTrue("most are real smiles", early.size >= earlyCount * 0.75)
    }

    @Test fun ratingsCount() {
        fun chance(liked: Boolean?): Float {
            val f = Foresight()
            var t = f.watch(Smiles(1), 0, 3000)
            val values = checkNotNull(run { repeat(30) { t += 100; f.onSeen(t, mapOf(Signal.FACE to 0.02f * it), true, limit) }; f.runUpTo(t + f.delayMs) })
            if (liked != null) f.rated = listOf(RunUp(values, liked))
            t = f.watch(Smiles(4), t, 6000)
            f.forgetScene()
            t += 5000
            repeat(30) { t += 100; f.onSeen(t, mapOf(Signal.FACE to 0.02f * it), true, limit + 0.1f) }
            return f.outlook.chance!!
        }
        val none = chance(null)
        assertTrue("$none ${chance(false)}", chance(false) < none)
        assertTrue("$none ${chance(true)}", chance(true) > none)
    }

    @Test fun regrettedEarlyPhotosTakeTheTrustAway() {
        val f = Foresight()
        val smiles = Smiles(1)
        val t = f.watch(smiles, 0, 20_000)
        assertTrue(f.outlook.trusted)
        f.regretted = 40
        f.watch(smiles, t, 1)
        assertFalse(f.outlook.trusted)
    }

    @Test fun isKept() {
        val f = Foresight()
        f.watch(Smiles(1), 0, 20_000)
        val g = Foresight().apply { load(f.save()) }
        assertEquals(f.outlook.copy(chance = null), g.outlook)
        assertEquals(f.save(), g.save())
        for (bad in listOf("", "1", "1;01", "1;01;NaN", "9;1;" + "1 ".repeat(23), "x;;;")) assertEquals(bad, Foresight().save(), Foresight().apply { load(bad) }.save())
        g.forgetAll()
        assertEquals(Foresight().save(), g.save())
    }

    @Test fun nothingWithoutSomebodyOrAfterAGap() {
        val f = Foresight()
        f.onSeen(100, mapOf(Signal.FACE to 0.2f), false, limit)
        assertNull(f.outlook.chance)
        f.onSeen(200, mapOf(Signal.FACE to 0.2f), true, limit)
        assertNotNull(f.outlook.chance)
        assertNull("too long ago", f.runUpTo(5000))
        f.onSeen(9000, mapOf(Signal.FACE to 0.2f), true, limit)
        assertNull(f.runUpTo(1300))
        assertFalse(f.shouldPrepare(9000))
    }
}
