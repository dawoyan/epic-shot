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
    var stops = 0
        private set
    var triggers = 0
        private set
    private var job: Job? = null

    override fun triggerOnFocus(holdMs: Long) {
        triggers++
        update { it.copy(buttonsHeld = true) }
        if (manualFocus) return
        job = scope.launch {
            delay(focusDelayMs)
            update { it.copy(focusAcquired = true) }
            delay(shutterDelayMs)
            if (!shutterBlocked) update { it.copy(shutterOpen = true, exposureCount = it.exposureCount + 1) }
            delay(holdMs)
            update { it.copy(shutterOpen = false, focusAcquired = false, buttonsHeld = false) }
        }
    }

    override fun stop() {
        stops++
        job?.cancel()
        update { it.copy(focusAcquired = false, buttonsHeld = false) }
    }

    private fun update(change: (RemoteStatus.Ready) -> RemoteStatus) {
        (status.value as? RemoteStatus.Ready)?.let { status.value = change(it) }
    }

    companion object {
        val READY = RemoteStatus.Ready(focusAcquired = false, shutterOpen = false, exposureCount = 0, buttonsHeld = false)
    }
}
