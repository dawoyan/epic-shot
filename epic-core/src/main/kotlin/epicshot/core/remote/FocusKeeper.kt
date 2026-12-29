package epicshot.core.remote

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/** Decides whether the Sony should hold its focus now. Only used from one thread. */
class FocusWish {
    private var lastSeenMs: Long? = null

    /** [allowed] covers the switch, the dry run, heat and battery. [inFrame] is a person or a pet in the Sony's view. */
    fun update(nowMs: Long, allowed: Boolean, inFrame: Boolean, triggerReady: Boolean): Boolean {
        if (inFrame) lastSeenMs = nowMs
        return allowed && triggerReady && lastSeenMs.let { it != null && nowMs - it < GONE_MS }
    }

    companion object {
        /** Start value. */
        const val GONE_MS = 2000L
    }
}

/** Holds the focus while [wanted] is true. When this is cancelled, the button is released as well. */
suspend fun keepFocus(remote: CameraRemote, wanted: StateFlow<Boolean>) {
    try {
        wanted.collectLatest { on ->
            if (!on) remote.releaseFocus()
            else while (true) {
                remote.holdFocus()
                delay(CHECK_MS)
            }
        }
    } finally {
        remote.releaseFocus()
    }
}

private const val CHECK_MS = 500L
