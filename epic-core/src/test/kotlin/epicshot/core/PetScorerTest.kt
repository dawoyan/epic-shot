package epicshot.core

import epicshot.core.detect.Box
import epicshot.core.detect.PetScorer
import epicshot.core.detect.SeenObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetScorerTest {
    private val frame = Box.centered(0.8f)

    private fun pet(x: Float, y: Float, w: Float = 0.3f, h: Float = 0.3f) =
        SeenObject("cat", 0.8f, Box(x - w / 2, y - h / 2, x + w / 2, y + h / 2))

    /** The score after the pet has been in the same place for a moment. */
    private fun settled(pet: SeenObject) = PetScorer().run { score(0, listOf(pet), frame); score(200, listOf(pet), frame)!! }

    @Test fun noPet() = assertNull(PetScorer().score(0, emptyList(), frame))

    @Test fun wholePetInTheMiddleIsBest() = assertEquals(1f, settled(pet(0.5f, 0.5f)), 1e-4f)

    @Test fun oneSightingIsNotEnough() =
        assertTrue(PetScorer().score(0, listOf(pet(0.5f, 0.5f)), frame)!! < 0.5f)

    @Test fun smallOrCutOffPetIsPoor() {
        assertEquals(0f, settled(pet(0.5f, 0.5f, 0.08f, 0.08f)))
        assertEquals(0f, settled(pet(0.12f, 0.5f)))                    // half outside the Sony frame
        assertTrue(settled(pet(0.5f, 0.5f, 1f, 0.6f)) < 0.5f)         // continues outside the picture
    }

    @Test fun offCentreIsWorseButStillPossible() {
        val score = settled(pet(0.7f, 0.5f))
        assertTrue("$score", score in 0.6f..0.99f)
    }

    @Test fun runningPetWaitsUntilItHoldsStill() {
        val scorer = PetScorer()
        scorer.score(0, listOf(pet(0.3f, 0.5f)), frame)
        assertTrue(scorer.score(200, listOf(pet(0.5f, 0.5f)), frame)!! < 0.4f)
        assertTrue(scorer.score(400, listOf(pet(0.5f, 0.5f)), frame)!! > 0.95f)
    }

    @Test fun bestOfSeveralPetsCounts() {
        val pets = listOf(pet(0.5f, 0.5f), pet(0.2f, 0.2f, 0.05f, 0.05f))
        val scorer = PetScorer()
        scorer.score(0, pets, frame)
        assertEquals(1f, scorer.score(200, pets, frame)!!, 1e-4f)
    }
}
