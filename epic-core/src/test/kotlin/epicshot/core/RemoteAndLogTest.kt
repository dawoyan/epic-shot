package epicshot.core

import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.remote.FakeRemotePort
import epicshot.core.remote.FireOptions
import epicshot.core.remote.FireResult
import epicshot.core.remote.RemoteStatus
import epicshot.core.remote.SequencedCameraRemote
import epicshot.core.score.bestOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteAndLogTest {
    private fun TestScope.setup() = FakeRemotePort(this).let { it to SequencedCameraRemote(it) { currentTime } }
    private val options = FireOptions()
    private suspend fun SequencedCameraRemote.shoot(options: FireOptions) = fire(options).result

    @Test fun reportsShotWithTimes() = runTest {
        val (port, remote) = setup()
        assertEquals(FireResult.Shot(150, 210), remote.shoot(options))
        assertEquals(0, port.stops)
        assertEquals(FireResult.Shot(150, 210), remote.shoot(options.copy(holdMs = 200)))
        assertFalse((port.status.value as RemoteStatus.Ready).buttonsHeld)
    }

    @Test fun manualFocusReleasesTheButtons() = runTest {
        val (port, remote) = setup()
        port.manualFocus = true
        assertEquals(FireResult.NoFocus, remote.shoot(options))
        assertEquals(1, port.stops)
        assertFalse((port.status.value as RemoteStatus.Ready).buttonsHeld)
        port.manualFocus = false
        assertEquals(FireResult.Shot(150, 210), remote.shoot(options))
    }

    @Test fun missingShutterReport() = runTest {
        val (port, remote) = setup()
        port.shutterBlocked = true
        assertEquals(FireResult.NoShutter, remote.shoot(options))
        assertEquals(1, port.stops)
    }

    @Test fun secondTriggerIsRefusedNotSent() = runTest {
        val (port, remote) = setup()
        val first = async { remote.shoot(options) }
        delay(50)
        assertEquals(FireResult.Busy, remote.shoot(options))
        assertEquals(FireResult.Shot(150, 210), first.await())
        assertEquals(1, port.triggers)
    }

    @Test fun connectionProblems() = runTest {
        val (port, remote) = setup()
        launch { delay(50); port.disconnect() }
        assertEquals(FireResult.ConnectionLost, remote.shoot(options))
        assertEquals(FireResult.NotConnected, remote.shoot(options))
        assertEquals(1, port.triggers)
    }

    @Test fun csvRoundTrip() {
        val record = TriggerRecord(
            1_798_000_000_123, 0.625f, mapOf(Signal.FACE to 0.5f, Signal.PET to 0.125f), Outcome.SHOT, 150, 210,
        )
        assertEquals(record, TriggerRecord.fromCsv(record.toCsv()))
        assertEquals(TriggerRecord.CSV_HEADER.split(",").size, record.toCsv().split(",").size)
        val dry = record.copy(outcome = Outcome.WOULD_TRIGGER, focusMs = null, shutterMs = null)
        assertEquals(dry, TriggerRecord.fromCsv(dry.toCsv()))
        assertNull(TriggerRecord.fromCsv(TriggerRecord.CSV_HEADER))
        assertNull(TriggerRecord.fromCsv("2026-01-01T0"))
    }

    @Test fun oldLinesWithRemovedDetectorsLoad() {
        val line = "2026-12-01T10:00:00Z,5,0.700,MOTION+FACE,MOTION=0.500 FACE=0.200 BURST=0.010,SHOT,400,900"
        val old = TriggerRecord.fromCsv(line)!!
        assertEquals(mapOf(Signal.FACE to 0.2f), old.parts)
        assertEquals(setOf("MOTION", "BURST"), old.removedParts.keys)
        assertEquals(Outcome.SHOT, old.outcome)
        assertEquals(old, TriggerRecord.fromCsv(old.toCsv()))
        assertEquals("nothing is lost", 0.5f, TriggerRecord.fromCsv("x,5,0.7,MOTION,MOTION=0.500,SHOT,,")!!.removedParts["MOTION"])
    }

    @Test fun theStrongestSignalDecides() {
        assertEquals(mapOf(Signal.PET to 0.9f), bestOf(mapOf(Signal.FACE to 0.1f, Signal.PET to 0.9f)).parts)
        assertEquals(0.8f, bestOf(mapOf(Signal.FACE to 0.8f, Signal.PET to Float.NaN)).total)
        assertEquals(1f, bestOf(mapOf(Signal.FACE to 3f)).total)
        assertEquals(0f, bestOf(emptyMap()).total)
    }
}
