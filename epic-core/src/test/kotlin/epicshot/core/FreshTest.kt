package epicshot.core

import epicshot.core.decide.Director
import epicshot.core.decide.PoseGate
import epicshot.core.decide.freshest
import epicshot.core.detect.Signal
import epicshot.core.gemma.gemmaPrompt
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreshTest {
    private fun nearest(vararg times: Long?) = freshest(10_000, times.toList()) { it }

    @Test fun nearestPictureToTheShutter() {
        assertEquals(10_100L, nearest(9_600, 10_100)!!)
        assertEquals(9_950L, nearest(9_950, null, 10_300)!!)
    }

    @Test fun oldPicturesAreNotShownAsNew() {
        assertNull(nearest(9_000))
        assertNull(nearest(null))
    }

    @Test fun oldLogLinesLoadAndNewOnesKeepTheId() {
        val old = TriggerRecord.fromCsv("x,5,0.7,FACE,FACE=0.700,SHOT,400,900")!!
        assertNull(old.id)
        assertEquals(900L, old.shutterMs)
        for (outcome in Outcome.entries) {
            val new = TriggerRecord(5, 0.7f, mapOf(Signal.FACE to 0.7f), outcome, id = 1234)
            assertEquals(new, TriggerRecord.fromCsv(new.toCsv()))
        }
    }
}

class ModelPlanTest {
    private fun runs(person: (Long) -> Boolean): Int {
        val gate = PoseGate()
        return (0L until 10_000 step 100).count { gate.shouldRun(it, person(it)) }
    }

    @Test fun poseModelRunsForPeopleOnly() {
        assertEquals("nobody: once a second", 10, runs { false })
        assertEquals("somebody: always", 100, runs { true })
        assertEquals("two seconds with a person", 28, runs { it in 4000 until 6000 })
    }

    private val none = Taste(emptyList(), emptyList())
    private val look = Look(floatArrayOf(1f, 0f), null)
    private val rated = Taste(List(5) { look }, List(5) { look })
    private val smile = mapOf(Signal.FACE to 1f)

    @Test fun noFingerprintWhenNothingNeedsIt() {
        val d = Director(directorConfig())
        assertFalse(d.needsLook(0, smile, none, gemmaFree = false, gemmaSaidYes = false))
        assertFalse(d.needsLook(0, emptyMap(), rated, gemmaFree = false, gemmaSaidYes = false))
    }

    @Test fun fingerprintForGemmaLearningAndTheLastShot() {
        val d = Director(directorConfig())
        assertTrue("Gemma can be asked", d.needsLook(0, emptyMap(), none, gemmaFree = true, gemmaSaidYes = false))
        assertTrue("her answer still counts", d.needsLook(0, emptyMap(), none, gemmaFree = false, gemmaSaidYes = true))
        assertTrue("taste judges a smile", d.needsLook(0, smile, rated, gemmaFree = false, gemmaSaidYes = false))
        assertTrue("taste looks for nice views", Director(directorConfig().copy(nice = true)).needsLook(0, emptyMap(), rated, gemmaFree = false, gemmaSaidYes = false))

        val pet = mapOf(Signal.PET to 0.8f)
        assertFalse("no shot yet", d.needsLook(0, pet, none, gemmaFree = false, gemmaSaidYes = false))
        d.onOutcome(Outcome.SHOT, look)
        assertTrue("same pet as in the last shot?", d.needsLook(0, pet, none, gemmaFree = false, gemmaSaidYes = false))
        assertFalse("a smile may fire again anyway", d.needsLook(0, smile, none, gemmaFree = false, gemmaSaidYes = false))
        val pictures = (1000L until 11_000 step 100).count { d.needsLook(it, emptyMap(), none, gemmaFree = true, gemmaSaidYes = false) }
        assertEquals("while the scene stays the same, twice a second", 20, pictures)
    }

    @Test fun gemmaIsAskedOnlyWhenItMakesSense() {
        val d = Director(directorConfig())
        assertTrue(d.askGemma(anybodySeen = true, mayRun = true))
        assertFalse(d.askGemma(anybodySeen = false, mayRun = true))
        assertFalse("hot or battery low", d.askGemma(anybodySeen = true, mayRun = false))
        assertTrue("views count too", Director(directorConfig().copy(nice = true)).askGemma(anybodySeen = false, mayRun = true))
        d.onOutcome(Outcome.SHOT, look)
        assertFalse("just photographed", d.askGemma(anybodySeen = true, mayRun = true))
    }

    @Test fun niceAddsToTheNormalQuestion() {
        val normal = gemmaPrompt(false)
        val both = gemmaPrompt(true)
        for (word in listOf("a smile, a laugh", "a hug", "pet in a nice pose")) assertTrue(word in normal && word in both)
        assertTrue("beautiful view" in both && "beautiful view" !in normal)
    }
}
