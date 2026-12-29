package epicshot.core.remote

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one "Trigger on focus" at a time and follows it to its end. alpharemote waits for focus
 * without a limit and treats a second trigger as a cancellation, so both are handled here.
 * Holding the focus, firing and releasing share one lock, so none of them runs into another.
 */
class SequencedCameraRemote(private val port: RemotePort, private val clockMs: () -> Long) : CameraRemote {
    override val status: StateFlow<RemoteStatus> = port.status
    /** Refuses a second trigger. */
    private val triggerLock = Mutex()
    /** Taken for everything that presses or releases a button. */
    private val buttonLock = Mutex()
    /** Since when the half press of [holdFocus] is sent. Under the button lock. */
    private var heldSinceMs: Long? = null

    private val ready get() = status.value as? RemoteStatus.Ready

    override suspend fun fire(options: FireOptions, onShutter: () -> Unit): FireReport {
        if (!triggerLock.tryLock()) return FireReport(FireResult.Busy)
        try {
            return buttonLock.withLock {
                val before = ready
                // The Sony forgets its buttons when the connection breaks, so it is asked, not only remembered.
                val heldMs = heldSinceMs?.takeIf { before?.buttonsHeld == true }?.let { clockMs() - it }
                // Every end of the sequence below releases the half press as well.
                heldSinceMs = null
                if (before == null) FireReport(FireResult.NotConnected)
                else FireReport(runAndRelease(options, before.exposureCount, onShutter), heldMs)
            }
        } finally {
            triggerLock.unlock()
        }
    }

    private suspend fun runAndRelease(options: FireOptions, exposuresBefore: Int, onShutter: () -> Unit): FireResult {
        var finished = false
        try {
            return run(options, exposuresBefore, onShutter).also {
                finished = it is FireResult.Shot || it == FireResult.ConnectionLost
            }
        } finally {
            if (!finished) port.stop()
            withContext(NonCancellable) { if (!released()) releaseForSure() }
        }
    }

    private suspend fun run(options: FireOptions, exposuresBefore: Int, onShutter: () -> Unit): FireResult {
        val start = clockMs()
        // It starts with a half press. When that is held already, the camera has focus and goes straight on.
        port.triggerOnFocus(options.holdMs)

        // A short exposure can end before we look, so a new exposure also proves focus.
        val focused = withTimeoutOrNull(options.focusTimeoutMs) {
            status.first { it !is RemoteStatus.Ready || it.focusAcquired || it.exposureCount > exposuresBefore }
        } ?: return FireResult.NoFocus
        if (focused !is RemoteStatus.Ready) return FireResult.ConnectionLost
        val focusMs = clockMs() - start

        val exposed = withTimeoutOrNull(options.shutterTimeoutMs + options.holdMs) {
            status.first { it !is RemoteStatus.Ready || it.exposureCount > exposuresBefore }
        } ?: return FireResult.NoShutter
        if (exposed !is RemoteStatus.Ready) return FireResult.ConnectionLost
        val shutterMs = clockMs() - start
        onShutter()
        return FireResult.Shot(focusMs, shutterMs)
    }

    override suspend fun holdFocus() {
        // A sequence is running. It ends with a release, and the next call holds again.
        if (!buttonLock.tryLock()) return
        try {
            val now = ready
            val since = heldSinceMs?.takeIf { now?.buttonsHeld == true }
            if (now == null) heldSinceMs = null
            if (now == null || since != null && clockMs() - since < (if (now.focusAcquired) REFOCUS_MS else NO_FOCUS_MS)) return
            if (since != null) letGo()
            heldSinceMs = clockMs()
            port.pressHalf()
            withTimeoutOrNull(RELEASE_TIMEOUT_MS) { status.first { it !is RemoteStatus.Ready || it.buttonsHeld } }
        } finally {
            buttonLock.unlock()
        }
    }

    override suspend fun releaseFocus() = withContext(NonCancellable) {
        buttonLock.withLock { if (heldSinceMs != null) letGo() }
    }

    private suspend fun letGo() {
        heldSinceMs = null
        if (ready != null) releaseForSure()
    }

    /** STOP alone is not enough: alpharemote then only releases the buttons of a sequence that is still running. */
    private suspend fun releaseForSure() {
        port.releaseHalf()
        if (released()) return
        port.stop()
        port.releaseHalf()
        released()
    }

    /** False when a button is still held after a while. */
    private suspend fun released(): Boolean = withTimeoutOrNull(RELEASE_TIMEOUT_MS) {
        status.first { it !is RemoteStatus.Ready || !it.buttonsHeld }
    } != null

    companion object {
        private const val RELEASE_TIMEOUT_MS = 1500L
        // Start values
        /** The subject may have moved, so the camera focuses again after this time. */
        const val REFOCUS_MS = 10_000L
        /** A half press that found no focus does not find it later either. */
        const val NO_FOCUS_MS = 2000L
    }
}
