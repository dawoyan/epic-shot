package epicshot.core.remote

import kotlinx.coroutines.flow.StateFlow

sealed interface RemoteStatus {
    data object Disconnected : RemoteStatus
    data object Connecting : RemoteStatus
    data object NotPaired : RemoteStatus
    /** Paired, but the Bluetooth remote option is off in the camera menu. */
    data object RemoteDisabled : RemoteStatus
    data class Failed(val reason: String) : RemoteStatus
    data class Ready(
        val focusAcquired: Boolean,
        val shutterOpen: Boolean,
        val exposureCount: Int,
        val buttonsHeld: Boolean,
    ) : RemoteStatus
}

data class FireOptions(
    val focusTimeoutMs: Long = 2000,
    val shutterTimeoutMs: Long = 3000,
    /** How long the shutter stays fully pressed. 0 releases at once, as alpharemote does by default. */
    val holdMs: Long = 0,
)

sealed interface FireResult {
    /** The camera reported an opened shutter. Times count from the trigger. */
    data class Shot(val focusMs: Long, val shutterMs: Long) : FireResult
    /** No focus reported: manual focus, or the autofocus did not find the subject. */
    data object NoFocus : FireResult
    /** Focus was reported, but no opened shutter. */
    data object NoShutter : FireResult
    data object NotConnected : FireResult
    data object ConnectionLost : FireResult
    data object Busy : FireResult
}

interface CameraRemote {
    val status: StateFlow<RemoteStatus>
    /** [onShutter] is called at the moment the camera reports the shutter, before the buttons are released. */
    suspend fun fire(options: FireOptions, onShutter: () -> Unit = {}): FireResult
}

/** The few raw actions the fire sequence needs. The real one calls alpharemote. */
interface RemotePort {
    val status: StateFlow<RemoteStatus>
    fun triggerOnFocus(holdMs: Long)
    /** Drops whatever is pending and releases all buttons. */
    fun stop()
}
