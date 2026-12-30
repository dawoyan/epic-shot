package epicshot.photos

import epicshot.core.log.Outcome
import epicshot.core.taste.DislikeReason
import epicshot.core.taste.Look
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PhotoTest {
    private val look = Look(floatArrayOf(0.5f, -1f), floatArrayOf(0.25f))

    @Test fun everyResultIsKeptAndHasItsOwnName() {
        val names = Outcome.entries.map { outcome ->
            val back = photoFromJson(7, Photo(7, "Smile", 1, look, result = outcome).toJson())!!
            assertEquals(outcome, back.result)
            assertEquals(1, back.rating)
            assertArrayEquals(look.scene, back.look!!.scene, 0f)
            assertArrayEquals(look.pose, back.look!!.pose, 0f)
            back.result.photoLabel()
        }
        assertEquals(names.size, names.toSet().size)
        assertEquals(
            listOf("Sony photo taken", "No focus", "No shutter", "Connection lost", "Dry run"),
            listOf(Outcome.SHOT, Outcome.NO_FOCUS, Outcome.NO_SHUTTER, Outcome.CONNECTION_LOST, Outcome.WOULD_TRIGGER).map { it.photoLabel() },
        )
    }

    /** Written as 0.5.0 did: big-endian floats in Base64, no result. */
    @Test fun oldPicturesLoad() {
        val old = photoFromJson(1, """{"reason":"Smile","rating":-1,"scene":"PwAAAL+AAAA=","pose":"PoAAAA=="}""")!!
        assertArrayEquals(look.scene, old.look!!.scene, 0f)
        assertArrayEquals(look.pose, old.look!!.pose, 0f)
        assertEquals(-1, old.rating)
        assertNull(old.result)
        assertEquals("Result unknown", old.result.photoLabel())
        assertFalse(old.firedIsMissing)
    }

    @Test fun aPictureWithoutFingerprintIsKept() {
        val back = photoFromJson(1, Photo(1, "Pet", result = Outcome.SHOT).toJson())!!
        assertNull(back.look)
        assertTrue(back.firedIsMissing)
        assertFalse(back.copy(fired = File("x")).firedIsMissing)
        assertFalse(back.copy(result = Outcome.NO_FOCUS).firedIsMissing)
    }

    @Test fun galleryAndLookingAheadAreKept() {
        val back = photoFromJson(1, Photo(1, "Smile", 1, look, saved = mapOf(Kind.FIRED to "content://media/7"), before = floatArrayOf(1f, -0.5f), early = true,
            candidates = listOf(Candidate(null, look, floatArrayOf(2f)))).toJson())!!
        assertEquals(mapOf(Kind.FIRED to "content://media/7"), back.saved)
        assertArrayEquals(floatArrayOf(1f, -0.5f), back.before, 0f)
        assertTrue(back.early)
        assertArrayEquals(floatArrayOf(2f), back.candidates[0].before, 0f)
        assertFalse("liked", back.regretted)
        assertTrue(back.copy(rating = -1).regretted)
        assertTrue("fired too soon", back.copy(rating = -1, dislike = DislikeReason.WRONG_TIMING).regretted)
        assertFalse(back.copy(rating = -1, dislike = DislikeReason.BAD_PICTURE).regretted)
        assertFalse(back.copy(rating = -1, early = false).regretted)
    }

    @Test fun shotsAreThePicturesThatAreLeft() {
        val photo = Photo(1, "Smile", picture = File("a"), fired = File("b"), fullFired = File("c"))
        assertEquals(listOf(Kind.DECIDED to File("a"), Kind.FIRED to File("c")), photo.shots.map { it.kind to it.best })
        assertEquals(emptyList<Shot>(), photo.withoutPictures().shots)
    }

    @Test fun damagedFilesAreSkipped() = assertNull(photoFromJson(1, "{"))

    @Test fun dislikeReasonsDecideWhatTeaches() {
        fun teaches(rating: Int, reason: DislikeReason?) =
            photoFromJson(1, Photo(1, "Smile", rating, look, dislike = reason).toJson())!!.also { assertEquals(reason, it.dislike) }.teaches
        assertTrue(teaches(1, null))
        assertTrue("as before", teaches(-1, null))
        assertTrue(teaches(-1, DislikeReason.BAD_MOMENT))
        assertTrue(teaches(-1, DislikeReason.BAD_LOOK))
        assertFalse(teaches(-1, DislikeReason.WRONG_TIMING))
        assertFalse(teaches(-1, DislikeReason.BAD_PICTURE))
        assertFalse("not rated", teaches(0, null))
        assertFalse("no fingerprint", Photo(1, "Smile", 1).teaches)
    }

    @Test fun wantedMomentsKeepTheirPicturesUntilOneIsChosen() {
        val back = photoFromJson(1, Photo(1, "x", wanted = true, note = "why", candidates = listOf(Candidate(null, look), Candidate(null, null))).toJson())!!
        assertTrue(back.wanted)
        assertEquals("why", back.note)
        assertArrayEquals(look.scene, back.candidates[0].look!!.scene, 0f)
        assertNull(back.candidates[1].look)
        assertFalse(back.teaches)
    }
}
