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

class FireReport(
    val result: FireResult,
    /** How long the focus was held in advance, or null when it was not. */
    val heldMs: Long? = null,
)

interface CameraRemote {
    val status: StateFlow<RemoteStatus>
    /** [onShutter] is called at the moment the camera reports the shutter, before the buttons are released. */
    suspend fun fire(options: FireOptions, onShutter: () -> Unit = {}): FireReport

    /**
     * Presses the shutter half and keeps it. Call it again and again while the focus is wanted: it
     * does nothing while all is well, and focuses again when that is due.
     */
    suspend fun holdFocus()
    /** Releases what [holdFocus] pressed. Does nothing otherwise. */
    suspend fun releaseFocus()
}

/** The few raw actions the fire sequence needs. The real one calls alpharemote. */
interface RemotePort {
    val status: StateFlow<RemoteStatus>
    fun triggerOnFocus(holdMs: Long)
    fun pressHalf()
    fun releaseHalf()
    /** Drops whatever is pending and releases its buttons. Does not release a plain half press. */
    fun stop()
}
