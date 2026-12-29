package epicshot.core

import epicshot.core.detect.Body
import epicshot.core.detect.BodyPoint
import epicshot.core.detect.FaceReading
import epicshot.core.detect.PoseScorer
import epicshot.core.detect.SmileScorer
import epicshot.core.detect.GroupFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneSignalsTest {
    /** A standing person, 0.2 from shoulder to hip. */
    private fun body(dx: Float = 0f, dy: Float = 0f, leftWristY: Float = 0.5f, rightWristY: Float = 0.5f, wristVisibility: Float = 1f): Body {
        fun p(x: Float, y: Float, v: Float = 1f) = BodyPoint(x + dx, y + dy, v)
        return Body(
            nose = p(0.5f, 0.2f),
            shoulders = listOf(p(0.45f, 0.3f), p(0.55f, 0.3f)),
            hips = listOf(p(0.45f, 0.5f), p(0.55f, 0.5f)),
            wrists = listOf(p(0.4f, leftWristY, wristVisibility), p(0.6f, rightWristY, wristVisibility)),
            ankles = listOf(p(0.45f, 0.9f), p(0.55f, 0.9f)),
        )
    }

    private fun smile(vararg faces: FaceReading) = SmileScorer().score(0, faces.map { GroupFace(1f, it) })

    @Test fun faceNeedsSmileAndOpenEyes() {
        assertNull(smile())
        assertEquals(0.1f, smile(FaceReading(0.7f, 0.05f))!!, 1e-5f)
        assertEquals(1f, smile(FaceReading(1f, 0.55f))!!, 1e-5f)
        // Laughing with closed eyes, and an open mouth without a smile
        assertEquals(1f, smile(FaceReading(0.9f, 0.1f, mouthOpen = 0.4f))!!, 1e-5f)
        assertEquals(0f, smile(FaceReading(0f, 1f, mouthOpen = 1f))!!, 1e-5f)
        assertEquals(0.6f, smile(FaceReading(0.1f, 1f), FaceReading(0.42f, 0.9f))!!, 1e-5f)
    }

    private val smiling = GroupFace(1f, FaceReading(0.8f, 1f))
    private val blinking = GroupFace(1f, FaceReading(0.1f, 0.1f))

    @Test fun aSmileWaitsForSomebodyWhoBlinks() {
        val s = SmileScorer()
        assertEquals(1f, s.score(0, listOf(smiling, GroupFace(1f, FaceReading(0f, 1f))))!!, 1e-5f)
        assertEquals(0.3f, s.score(1000, listOf(smiling, blinking))!!, 1e-5f)
        assertEquals("open eyes again", 1f, s.score(1200, listOf(smiling, smiling))!!, 1e-5f)
        // Looking away or laughing with closed eyes does not count as blinking.
        assertEquals(1f, SmileScorer().score(0, listOf(smiling, blinking.copy(facing = 0.1f)))!!, 1e-5f)
        assertEquals(1f, SmileScorer().score(0, listOf(smiling, GroupFace(1f, FaceReading(0.8f, 0.1f, mouthOpen = 0.5f))))!!, 1e-5f)
    }

    @Test fun nobodyBlocksASmileForLongerThanThreeSeconds() {
        val s = SmileScorer()
        // The face is lost once, which must not start the time again.
        val values = (0L..5000L step 100).associateWith { s.score(it, if (it == 1500L) listOf(blinking) else listOf(smiling, blinking))!! }
        assertTrue(values.filterKeys { it < 3000 }.values.all { it < 0.36f })
        assertTrue(values.filterKeys { it >= 3000 }.values.all { it == 1f })
        // A later smile waits again.
        s.score(6200, listOf(blinking, blinking))
        assertEquals(0.3f, s.score(6300, listOf(smiling, blinking))!!, 1e-5f)
    }

    @Test fun raisedHands() {
        assertNull(PoseScorer().score(0, emptyList()))
        assertEquals(0f, PoseScorer().score(0, listOf(body()))!!)
        assertEquals(0.4f, PoseScorer().score(0, listOf(body(leftWristY = 0.1f)))!!)
        assertEquals(1f, PoseScorer().score(0, listOf(body(leftWristY = 0.1f, rightWristY = 0.1f)))!!)
        assertEquals(0f, PoseScorer().score(0, listOf(body(leftWristY = 0.1f, rightWristY = 0.1f, wristVisibility = 0.1f)))!!)
    }

    @Test fun fastBodyScoresHigherThanSlowOne() {
        fun moving(perFrame: Float) = PoseScorer().run { score(0, listOf(body())); score(100, listOf(body(dy = -perFrame)))!! }
        assertEquals(0f, moving(0f))
        assertTrue(moving(0.01f) < 0.2f)
        assertTrue(moving(0.08f) > 0.9f)
    }

    @Test fun anotherPersonIsNotMotion() {
        val scorer = PoseScorer()
        scorer.score(0, listOf(body()))
        assertEquals(0f, scorer.score(100, listOf(body(dx = 0.8f)))!!)
        // After a gap there is nothing to compare with.
        assertEquals(0f, scorer.score(5000, listOf(body(dx = 0.7f)))!!)
    }
}
