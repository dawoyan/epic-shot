package epicshot.core

import epicshot.core.detect.funnyFace
import epicshot.core.log.Outcome
import epicshot.core.remote.RemoteStatus
import epicshot.core.status.Fix
import epicshot.core.status.blockers
import epicshot.core.status.momentText
import epicshot.core.trigger.Amount
import epicshot.core.trigger.Decision
import epicshot.core.trigger.TriggerConfig
import epicshot.core.trigger.TriggerPolicy
import epicshot.core.trigger.TriggerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhyNoPhotoTest {
    private val ready = RemoteStatus.Ready(focusAcquired = false, shutterOpen = false, exposureCount = 0, buttonsHeld = false)

    @Test fun nothingBlocksAConnectedCamera() {
        assertTrue(blockers(false, true, true, ready, Outcome.SHOT).isEmpty())
        assertTrue(blockers(false, true, true, ready, null).isEmpty())
    }

    @Test fun everyBlockerIsNamed() {
        assertEquals(listOf(Fix.REAL_PHOTOS), blockers(true, true, true, ready, null).map { it.fix })
        assertEquals(listOf(Fix.REAL_PHOTOS, Fix.PAIR), blockers(true, true, false, RemoteStatus.Disconnected, null).map { it.fix })
        assertEquals(listOf(Fix.ALLOW_BLUETOOTH), blockers(false, false, false, RemoteStatus.Disconnected, null).map { it.fix })
        assertTrue("not connected" in blockers(false, true, true, RemoteStatus.Disconnected, null).single().text)
        assertTrue("focus" in blockers(false, true, true, ready, Outcome.NO_FOCUS).single().text)
    }

    @Test fun momentIsExplained() {
        val c = TriggerConfig()
        fun text(v: Float, s: TriggerState, name: String? = "Smile", outside: Int = 0) = momentText(Decision(v, v, false, s), c, name, outside)
        assertEquals("Smile is at 0.40. It needs 0.55.", text(0.4f, TriggerState.ARMED))
        assertTrue("outside" in text(0f, TriggerState.ARMED, null, 1))
        assertTrue("Nobody" in text(0f, TriggerState.ARMED, null))
        assertTrue("Sees person" in momentText(Decision(0f, 0f, false, TriggerState.ARMED), c, null, 0, "person"))
        assertTrue("Same moment" in text(0.9f, TriggerState.WAITING_FOR_LOW))
    }

    @Test fun aLongSmileFiresAgain() {
        fun fires(repeatMs: Long) = TriggerPolicy(TriggerConfig(repeatMs = repeatMs)).run { (0L..20_000L step 100).count { onScore(it, 0.9f).fire } }
        assertEquals(1, fires(0))
        assertEquals(3, fires(8000))
        assertEquals(1, Amount.FEWER.trigger.let { c -> TriggerPolicy(c).run { (0L..60_000L step 100).count { onScore(it, 1f).fire } } })
    }

    @Test fun funnyFaces() {
        assertEquals(0f, funnyFace(mapOf("mouthPucker" to 0.4f, "jawOpen" to 0.05f, "eyeBlinkLeft" to 0.1f), 1f))
        assertTrue(funnyFace(mapOf("jawOpen" to 0.3f), 1f) < 0.55f)
        assertTrue(funnyFace(mapOf("jawOpen" to 0.7f), 1f) > 0.9f)
        assertTrue(funnyFace(mapOf("eyeBlinkLeft" to 0.8f, "eyeBlinkRight" to 0.1f), 1f) > 0.9f)
        assertEquals(0f, funnyFace(mapOf("mouthLeft" to 0.9f), 0.1f))
    }
}
