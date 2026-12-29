package epicshot.core

import epicshot.core.decide.freshest
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
