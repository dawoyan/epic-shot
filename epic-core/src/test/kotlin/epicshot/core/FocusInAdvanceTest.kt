package epicshot.core

import epicshot.core.decide.Observation
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.log.medianShutterMs
import epicshot.core.remote.FakeRemotePort
import epicshot.core.remote.FireOptions
import epicshot.core.remote.FireResult
import epicshot.core.remote.FocusWish
import epicshot.core.remote.RemoteStatus
import epicshot.core.remote.SequencedCameraRemote
import epicshot.core.remote.keepFocus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FocusInAdvanceTest {
    private class Setup(scope: TestScope) {
        val port = FakeRemotePort(scope)
        val remote = SequencedCameraRemote(port) { scope.currentTime }
        val wanted = MutableStateFlow(false)
        val keeper: Job = scope.launch { keepFocus(remote, wanted) }
        val held get() = (port.status.value as? RemoteStatus.Ready)?.buttonsHeld == true
    }

    private fun test(block: suspend TestScope.(Setup) -> Unit) = runTest {
        val s = Setup(this)
        block(s)
        s.keeper.cancel()
        s.keeper.join()
        assertFalse("nothing is held at the end", s.held)
    }

    @Test fun heldFocusLeadsToOneFullPress() = test { s ->
        s.wanted.value = true
        delay(3000)
        assertTrue(s.held)
        val report = s.remote.fire(FireOptions())
        s.wanted.value = false
        assertEquals(FireResult.Shot(focusMs = 0, shutterMs = 60), report.result)
        assertEquals(3000L, report.heldMs)
        assertEquals(listOf("half", "full", "release"), s.port.buttons)
        assertFalse(s.held)
    }

    @Test fun switchedOffNothingChanges() = test { s ->
        delay(5000)
        val report = s.remote.fire(FireOptions())
        assertEquals(FireResult.Shot(150, 210), report.result)
        assertNull(report.heldMs)
        assertEquals(listOf("half", "full", "release"), s.port.buttons)
        assertEquals(0, s.port.stops)
    }

    @Test fun releasedWhenNoLongerWanted() = test { s ->
        s.wanted.value = true
        delay(1000)
        s.wanted.value = false
        delay(100)
        assertFalse(s.held)
        assertEquals(listOf("half", "release"), s.port.buttons)
    }

    @Test fun releasedWhenTheSessionStops() = test { s ->
        s.wanted.value = true
        delay(1000)
        s.keeper.cancel()
        s.keeper.join()
        assertFalse(s.held)
    }

    @Test fun stoppedRightAfterTheHalfPress() = test { s ->
        s.wanted.value = true
        delay(1)
        s.keeper.cancel()
        s.keeper.join()
        assertFalse(s.held)
    }

    @Test fun releasedAfterEveryFailedSequence() {
        test { s ->
            s.port.shutterBlocked = true
            s.wanted.value = true
            delay(1000)
            assertEquals(FireResult.NoShutter, s.remote.fire(FireOptions()).result)
            s.wanted.value = false
            assertFalse(s.held)
        }
        test { s ->
            s.port.manualFocus = true
            s.wanted.value = true
            delay(1000)
            assertEquals(FireResult.NoFocus, s.remote.fire(FireOptions()).result)
            s.wanted.value = false
            assertFalse(s.held)
        }
    }

    @Test fun focusesAgainEveryTenSeconds() = test { s ->
        s.wanted.value = true
        delay(25_000)
        assertEquals(listOf("half", "release", "half", "release", "half"), s.port.buttons)
    }

    @Test fun aHalfPressWithoutFocusIsRepeatedSooner() = test { s ->
        s.port.manualFocus = true
        s.wanted.value = true
        delay(5000)
        assertEquals(3, s.port.buttons.count { it == "half" })
    }

    @Test fun neverFiresIntoARelease() = test { s ->
        s.wanted.value = true
        // The camera only reacts to the second release, so refocusing takes a while. The trigger comes in the middle of it.
        s.port.ignoreReleases = 1
        delay(10_100)
        val shot = async { s.remote.fire(FireOptions()) }
        delay(100)
        assertEquals("waits for the lock", 0, s.port.triggers)
        assertTrue(shot.await().result is FireResult.Shot)
        s.wanted.value = false
        assertEquals(listOf("half", "release", "half", "full", "release"), s.port.buttons)
    }

    @Test fun aLostReleaseIsRepeated() = test { s ->
        s.wanted.value = true
        delay(1000)
        s.port.ignoreReleases = 1
        s.wanted.value = false
        delay(2000)
        assertFalse(s.held)
    }

    @Test fun lostConnectionDoesNotBlockTheNextSession() = test { s ->
        s.wanted.value = true
        delay(1000)
        s.port.disconnect()
        delay(2000)
        s.keeper.cancel()
        s.keeper.join()
        s.port.status.value = FakeRemotePort.READY
        s.port.buttons.clear()

        val again = MutableStateFlow(true)
        val next = launch { keepFocus(s.remote, again) }
        delay(1000)
        assertTrue(s.held)
        val report = s.remote.fire(FireOptions())
        again.value = false
        assertEquals(FireResult.Shot(0, 60), report.result)
        assertEquals(1000L, report.heldMs)
        next.cancel()
    }

    @Test fun aShortInterruptionStartsTheHoldAgain() = test { s ->
        s.wanted.value = true
        delay(1000)
        s.port.disconnect()
        s.port.status.value = FakeRemotePort.READY // Back before anybody looked
        delay(600)
        assertTrue(s.held)
        assertEquals(listOf("half", "half"), s.port.buttons)
    }

    @Test fun holdsOnlyWhileSomebodyIsThere() {
        val w = FocusWish()
        assertFalse(w.update(0, true, inFrame = false, triggerReady = true))
        assertTrue(w.update(100, true, inFrame = true, triggerReady = true))
        assertTrue(w.update(2000, true, inFrame = false, triggerReady = true))
        assertFalse(w.update(2100, true, inFrame = false, triggerReady = true))
        assertFalse("pause", w.update(2200, true, inFrame = true, triggerReady = false))
        assertFalse("switch off, dry run, hot or battery low", w.update(2300, false, inFrame = true, triggerReady = true))
    }

    @Test fun theDirectorAsksForItOnlyBetweenShots() {
        val s = Session(mayHoldFocus = true)
        s.run(1000) { Observation(it, mapOf(Signal.FACE to 0f), subject = true) }
        assertFalse("still warming up", s.holding)
        s.run(2000) { Observation(it, mapOf(Signal.FACE to 0f), subject = true) }
        assertTrue(s.holding)
        s.run(1500) { Observation(it, mapOf(Signal.FACE to 1f), subject = true) }
        assertEquals(1, s.fires.size)
        s.run(1000) { Observation(it, mapOf(Signal.FACE to 1f), subject = true) }
        assertFalse("in the pause", s.holding)
        s.run(10_000) { Observation(it, mapOf(Signal.FACE to 0f), subject = true) }
        assertTrue(s.holding)
        s.run(3000) { Observation(it, emptyMap()) }
        assertFalse("nobody there", s.holding)
    }

    @Test fun mediansAreSeparate() {
        fun shot(ms: Long, held: Long?) = TriggerRecord(1, 1f, emptyMap(), Outcome.SHOT, 0, ms, focusHeldMs = held)
        val all = listOf(shot(1000, null), shot(1200, null), shot(1100, null), shot(300, 2000), TriggerRecord(1, 1f, emptyMap(), Outcome.NO_FOCUS))
        assertEquals(1100L, medianShutterMs(all, held = false))
        assertEquals(300L, medianShutterMs(all, held = true))
        assertNull(medianShutterMs(emptyList(), held = true))
        assertEquals(2000L, TriggerRecord.fromCsv(all[3].toCsv())!!.focusHeldMs)
    }
}
