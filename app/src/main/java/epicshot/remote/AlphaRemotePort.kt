package epicshot.remote

import android.content.Context
import android.util.Log
import epicshot.core.remote.RemotePort
import epicshot.core.remote.RemoteStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.staacks.alpharemote.camera.CameraAction
import org.staacks.alpharemote.camera.CameraActionPreset
import org.staacks.alpharemote.camera.CameraStateConnecting
import org.staacks.alpharemote.camera.CameraStateError
import org.staacks.alpharemote.camera.CameraStateGone
import org.staacks.alpharemote.camera.CameraStateIdentified
import org.staacks.alpharemote.camera.CameraStateNotBonded
import org.staacks.alpharemote.camera.CameraStateReady
import org.staacks.alpharemote.camera.CameraStateRemoteDisabled
import org.staacks.alpharemote.service.AlphaRemoteService
import org.staacks.alpharemote.service.ServiceRunning
import org.staacks.alpharemote.service.ServiceState

/** The only place where Epic Shot talks to alpharemote. The Bluetooth protocol stays in there. */
class AlphaRemotePort(private val context: Context, scope: CoroutineScope) : RemotePort {

    override val status: StateFlow<RemoteStatus> = AlphaRemoteService.serviceState
        .map(::toStatus)
        .stateIn(scope, SharingStarted.Eagerly, toStatus(AlphaRemoteService.serviceState.value))

    override fun triggerOnFocus(holdMs: Long) =
        send(CameraActionPreset.TRIGGER_ON_FOCUS, if (holdMs > 0) holdMs / 1000f else null)

    override fun pressHalf() = send(CameraActionPreset.SHUTTER_HALF, null, up = false)

    override fun releaseHalf() = send(CameraActionPreset.SHUTTER_HALF, null, down = false)

    override fun stop() = send(CameraActionPreset.STOP, null)

    private fun send(preset: CameraActionPreset, hold: Float?, down: Boolean = true, up: Boolean = true) {
        try {
            AlphaRemoteService.sendCameraAction(context, CameraAction(false, null, hold, null, preset), down, up)
        } catch (e: IllegalStateException) {
            // Android refused to start the service. The sequence reports this as a missing focus or shutter.
            Log.e("epicshot", "Command not sent", e)
        }
    }

    private fun toStatus(state: ServiceState): RemoteStatus {
        val camera = (state as? ServiceRunning)?.cameraState ?: return RemoteStatus.Disconnected
        return when (camera) {
            is CameraStateGone -> RemoteStatus.Disconnected
            is CameraStateConnecting, is CameraStateIdentified -> RemoteStatus.Connecting
            is CameraStateNotBonded -> RemoteStatus.NotPaired
            is CameraStateRemoteDisabled -> RemoteStatus.RemoteDisabled
            is CameraStateError -> RemoteStatus.Failed(camera.description.ifEmpty { camera.exception.toString() })
            is CameraStateReady -> RemoteStatus.Ready(
                focusAcquired = camera.focus.state,
                shutterOpen = camera.shutter.state,
                exposureCount = camera.exposureCount,
                buttonsHeld = camera.pressedButtons.isNotEmpty(),
            )
        }
    }
}
