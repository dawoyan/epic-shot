package epicshot.core.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** A pretend camera for tests. It follows the same steps as "Trigger on focus" in alpharemote. */
class FakeRemotePort(private val scope: CoroutineScope) : RemotePort {
    override val status = MutableStateFlow<RemoteStatus>(READY)
    var manualFocus = false
    var shutterBlocked = false
    var focusDelayMs = 150L
    var shutterDelayMs = 60L
    /** The release of the half press gets lost this many times. */
    var ignoreReleases = 0
    var stops = 0
        private set
    var triggers = 0
        private set
    /** What happened to the buttons, in order: half, full, release. */
    val buttons = mutableListOf<String>()
    private var focusing: Job? = null
    private var sequence: Job? = null

    override fun pressHalf() {
        val now = status.value as? RemoteStatus.Ready ?: return
        if (!now.buttonsHeld) buttons += "half"
        update { it.copy(buttonsHeld = true) }
        if (now.focusAcquired || focusing?.isActive == true || manualFocus) return
        focusing = scope.launch {
            delay(focusDelayMs)
            update { it.copy(focusAcquired = true) }
        }
    }

    override fun releaseHalf() {
        if (ignoreReleases > 0) { ignoreReleases--; return }
        release()
    }

    override fun triggerOnFocus(holdMs: Long) {
        triggers++
        pressHalf()
        sequence = scope.launch {
            // Waits without a limit, as alpharemote does.
            while ((status.value as? RemoteStatus.Ready)?.focusAcquired != true) delay(1)
            buttons += "full"
            delay(shutterDelayMs)
            if (!shutterBlocked) update { it.copy(shutterOpen = true, exposureCount = it.exposureCount + 1) }
            delay(holdMs)
            update { it.copy(shutterOpen = false) }
            release()
        }
    }

    /** As in alpharemote, this releases the buttons only while a sequence is running. */
    override fun stop() {
        stops++
        if (sequence?.isActive != true) return
        sequence?.cancel()
        release()
    }

    fun disconnect() {
        focusing?.cancel()
        sequence?.cancel()
        status.value = RemoteStatus.Disconnected
    }

    private fun release() {
        focusing?.cancel()
        if ((status.value as? RemoteStatus.Ready)?.buttonsHeld == true) buttons += "release"
        update { it.copy(focusAcquired = false, buttonsHeld = false) }
    }

    private fun update(change: (RemoteStatus.Ready) -> RemoteStatus) {
        (status.value as? RemoteStatus.Ready)?.let { status.value = change(it) }
    }

    companion object {
        val READY = RemoteStatus.Ready(focusAcquired = false, shutterOpen = false, exposureCount = 0, buttonsHeld = false)
    }
}
