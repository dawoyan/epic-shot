package epicshot.core

import epicshot.core.gemma.Supervisor
import epicshot.core.gemma.Supervisor.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupervisorTest {
    /** Ticks every second and returns what happened, with the time in seconds. */
    private fun Supervisor.watch(from: Long, to: Long, onStart: (Long, Long) -> Unit = { _, _ -> }): List<Pair<Long, Action>> =
        (from..to).asSequence().map { it to tick(it * 1000) }.filter { it.second != Action.None }.onEach { (t, a) -> if (a is Action.Start) onStart(a.id, t) }.toList()

    @Test fun oneThatNeverAnswersIsRestartedAndThenStopped() {
        val s = Supervisor()
        s.loaded(s.start(0).id)
        s.ask(0)
        // Each new process loads at once and then never answers either.
        val seen = s.watch(1, 1000) { id, t -> s.loaded(id); s.ask(t * 1000) }
        assertEquals(
            listOf(15L to 5000L, 35L to 30_000L, 80L to 120_000L, 215L to null),
            seen.filter { it.second is Action.End }.map { (t, a) -> t to (a as Action.End).againInMs },
        )
        assertEquals(listOf(20L, 65L, 200L), seen.filter { it.second is Action.Start }.map { it.first })
        assertTrue(s.isStopped)
        assertEquals(3, s.restarts)
        // "Try again" starts from the beginning.
        s.start(2_000_000)
        assertEquals(5000L, (s.failed(null, "x", 2_000_100) as Action.End).againInMs)
    }

    @Test fun loadingHasItsOwnLimit() {
        val s = Supervisor()
        s.start(0)
        assertEquals(90L, s.watch(1, 100).first().first)
    }

    @Test fun aGoodAnswerResetsTheCount() {
        val s = Supervisor()
        var id = s.start(0).id
        repeat(5) {
            assertTrue(s.loaded(id))
            assertTrue(s.answered(s.ask(0)!!))
            assertEquals(5000L, (s.failed(null, "crash", 0) as Action.End).againInMs)
            id = (s.tick(5000) as Action.Start).id
        }
    }

    @Test fun lateMessagesAreIgnored() {
        val s = Supervisor()
        val first = s.start(0).id
        assertTrue(s.loaded(first))
        val question = s.ask(0)!!
        assertNull("only one at a time", s.ask(1))
        s.tick(15_000)
        assertFalse(s.answered(question))
        assertEquals(Action.None, s.failed(question, "late error", 15_100))
        val second = (s.tick(20_000) as Action.Start).id
        assertFalse(s.loaded(first))
        assertTrue(s.loaded(second))
        assertFalse(s.answered(question))
    }

    @Test fun switchedOffStaysOff() {
        val s = Supervisor()
        val id = s.start(0).id
        s.off()
        assertFalse(s.loaded(id))
        assertEquals(Action.None, s.failed(null, "its process ended", 10))
        assertEquals(emptyList<Any>(), s.watch(1, 500))
    }
}
