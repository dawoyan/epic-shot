package epicshot.core

import epicshot.core.detect.Box
import epicshot.core.detect.FaceReading
import epicshot.core.taste.Agreement
import epicshot.core.taste.DislikeReason
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TasteTest {
    private val random = Random(1)
    private val room = FloatArray(64) { random.nextFloat() - 0.5f }
    private val beach = FloatArray(64) { random.nextFloat() - 0.5f }
    private fun near(v: FloatArray, by: Float) = FloatArray(v.size) { v[it] + (random.nextFloat() - 0.5f) * by }

    private fun pose(armX: Float, smile: Float) = FloatArray(20).also { it[0] = armX; it[1] = -armX; it[2] = armX; it[3] = -armX; it[14] = smile }
    private fun armsUp() = Look(near(room, 0.1f), near(pose(0.9f, 0f), 0.1f))
    private fun armsDown() = Look(near(room, 0.1f), near(pose(-0.3f, 0f), 0.1f))

    @Test fun samePictureIsMostSimilar() {
        val look = armsUp()
        assertEquals(1f, look.similarity(look), 1e-4f)
        assertTrue(look.similarity(armsUp()) > 0.9f)
        assertTrue(look.similarity(armsDown()) < 0.6f)
        assertTrue(Look(room, null).similarity(Look(beach, null)) < 0.2f)
        assertTrue(look.similarity(Look(room, null)) < 0.35f)
    }

    @Test fun noOpinionBeforeEnoughRatings() {
        assertNull(Taste(List(9) { armsUp() }, emptyList()).score(armsUp()))
        assertNull(Taste(List(20) { armsUp() }, List(2) { armsDown() }).score(armsUp()))
    }

    @Test fun learnsWhichPoseIsLikedInTheSameRoom() {
        val taste = Taste(List(5) { armsUp() }, List(5) { armsDown() })
        assertTrue(taste.score(armsUp())!! > 0.8f)
        assertTrue(taste.score(armsDown())!! < 0.2f)
        assertTrue(Taste.signal(taste.score(armsUp())!!) > 0.75f)
        assertTrue(Taste.brake(taste.score(armsDown())!!) < 0.6f)
    }

    @Test fun unknownPicturesGetNoOpinion() {
        val taste = Taste(List(5) { armsUp() }, List(5) { armsDown() })
        val score = taste.score(Look(beach, null))!!
        assertEquals(0.5f, score, 0.05f)
        assertEquals(1f, Taste.brake(score))
        assertTrue(Taste.signal(score) < 0.2f)
    }

    @Test fun aFaceAloneIsEnoughForAPose() {
        assertNull(Look.pose(null, null, 0f, 0f, 0f, Box.centered(1f), 1.33f))
        val p = Look.pose(null, FaceReading(0.8f, 1f), 1f, 0.5f, 0.5f, Box.centered(1f), 1.33f)!!
        assertEquals(20, p.size)
        assertEquals(0.8f, p[14])
    }

    @Test fun agreementLeavesEachPictureOut() {
        assertNull("too few", Taste(List(25) { armsUp() }, List(24) { armsDown() }).agreement())
        assertEquals(Agreement(50, 50), Taste(List(25) { armsUp() }, List(25) { armsDown() }).agreement())
        // One that is unlike all others would only agree with itself.
        val odd = Taste(List(45) { armsUp() } + Look(beach, null), List(4) { armsDown() }).agreement()!!
        assertEquals(50, odd.of)
        val opposite = Taste(List(24) { armsUp() } + armsDown(), List(25) { armsDown() }).agreement()!!
        assertEquals("the one that contradicts the others", Agreement(49, 50), opposite)
        assertEquals(98, opposite.percent)
    }

    @Test fun onlyTheMomentItselfTeaches() {
        assertEquals(listOf(DislikeReason.BAD_MOMENT, DislikeReason.BAD_LOOK), DislikeReason.entries.filter { it.teaches })
    }
}
