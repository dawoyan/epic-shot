package epicshot.core.remote

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs one "Trigger on focus" at a time and follows it to its end. alpharemote waits for focus
 * without a limit and treats a second trigger as a cancellation, so both are handled here.
 */
class SequencedCameraRemote(private val port: RemotePort, private val clockMs: () -> Long) : CameraRemote {
    override val status: StateFlow<RemoteStatus> = port.status
    private val mutex = Mutex()

    override suspend fun fire(options: FireOptions, onShutter: () -> Unit): FireResult {
        if (!mutex.tryLock()) return FireResult.Busy
        var finished = false
        try {
            val before = status.value as? RemoteStatus.Ready
            if (before == null) {
                finished = true
                return FireResult.NotConnected
            }
            return run(options, before.exposureCount, onShutter).also {
                finished = it is FireResult.Shot || it == FireResult.ConnectionLost
            }
        } finally {
            if (!finished) port.stop()
            withContext(NonCancellable) { waitForRelease() }
            mutex.unlock()
        }
    }

    private suspend fun run(options: FireOptions, exposuresBefore: Int, onShutter: () -> Unit): FireResult {
        val start = clockMs()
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

    private suspend fun waitForRelease() {
        withTimeoutOrNull(RELEASE_TIMEOUT_MS) {
            status.first { it !is RemoteStatus.Ready || !it.buttonsHeld }
        }
    }

    private companion object {
        const val RELEASE_TIMEOUT_MS = 1500L
    }
}
