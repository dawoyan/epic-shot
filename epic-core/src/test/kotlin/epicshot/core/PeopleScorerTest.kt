package epicshot.core

import epicshot.core.detect.Box
import epicshot.core.detect.FaceReading
import epicshot.core.detect.GroupFace
import epicshot.core.detect.PeopleScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleScorerTest {
    private val frame = Box.centered(0.8f)
    private val looking = GroupFace(1f, FaceReading(0f, 0.9f))
    private val smiling = GroupFace(1f, FaceReading(0.8f, 0.9f))
    private val away = GroupFace(0.1f, FaceReading(0f, 0.9f))
    private fun person(x: Float, w: Float = 0.2f, h: Float = 0.6f) = Box(x - w / 2, 0.8f - h, x + w / 2, 0.8f)

    @Test fun oneOrNobodyIsNoGroup() {
        assertNull(PeopleScorer.score(emptyList(), emptyList(), frame))
        assertNull(PeopleScorer.score(listOf(person(0.5f)), listOf(looking), frame))
        assertNull(PeopleScorer.score(listOf(person(0.5f), person(0.02f)), emptyList(), frame)) // second one outside
    }

    @Test fun lookingAtTheCameraIsNotEnough() {
        val people = listOf(person(0.3f), person(0.6f))
        assertEquals(0.35f, PeopleScorer.score(people, listOf(looking, looking), frame)!!, 1e-4f)
        assertEquals(1f, PeopleScorer.score(people, listOf(smiling, looking), frame)!!, 1e-4f)
        assertEquals(1f, PeopleScorer.score(people, listOf(smiling, smiling), frame)!!, 1e-4f)
        assertTrue(PeopleScorer.score(people, listOf(smiling, away), frame)!! <= 0.55f)
        assertEquals("one face not found", 0.5f, PeopleScorer.score(people, listOf(smiling), frame)!!, 1e-4f)
        val blinking = GroupFace(1f, FaceReading(0f, 0.1f))
        assertTrue("a closed pair of eyes", PeopleScorer.score(people, listOf(smiling, blinking), frame)!! <= 0.35f)
    }

    @Test fun closeTogether() {
        assertEquals(0f, PeopleScorer.score(listOf(person(0.4f), person(0.58f)), emptyList(), frame)!!)
        assertTrue(PeopleScorer.score(listOf(person(0.45f), person(0.54f)), emptyList(), frame)!! > 0.7f)
        // Someone small behind a big person is far away, not close.
        assertEquals(0f, PeopleScorer.score(listOf(person(0.5f, 0.3f, 0.7f), person(0.5f, 0.1f, 0.2f)), emptyList(), frame)!!)
    }
}
