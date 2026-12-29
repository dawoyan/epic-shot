package epicshot.core.status

import epicshot.core.log.Outcome
import epicshot.core.remote.RemoteStatus
import epicshot.core.trigger.Decision
import epicshot.core.trigger.TriggerConfig
import epicshot.core.trigger.TriggerState
import java.util.Locale

/** What the user can press to remove a blocker. */
enum class Fix { REAL_PHOTOS, ALLOW_BLUETOOTH, PAIR }

/** Something that keeps every photo from being taken, whatever the score is. */
data class Blocker(val text: String, val fix: Fix? = null)

fun blockers(
    dryRun: Boolean, bluetoothAllowed: Boolean, paired: Boolean, remote: RemoteStatus, lastOutcome: Outcome?,
    tooSlow: Boolean = false, searchingArea: Boolean = false,
): List<Blocker> = listOfNotNull(
    if (dryRun) Blocker("Dry run is on. Moments are only written to the log.", Fix.REAL_PHOTOS) else null,
    if (tooSlow) Blocker("This phone is too slow at the moment. It needs more than 2 seconds per picture, so moments are over before they are seen. Let it cool down or close other apps.") else null,
    if (searchingArea) Blocker("Looking for the Sony's area in the phone's picture. Keep the phone still.") else null,
    when {
        remote is RemoteStatus.Ready -> when (lastOutcome) {
            Outcome.NO_FOCUS -> Blocker("The Sony did not report focus last time. Try AF-C, or point it at something it can focus on.")
            Outcome.NO_SHUTTER -> Blocker("The Sony focused but reported no shot last time. Raise \"Hold the shutter\" in Settings.")
            else -> null
        }
        !bluetoothAllowed -> Blocker("Android does not let Epic Shot use Bluetooth yet.", Fix.ALLOW_BLUETOOTH)
        remote == RemoteStatus.NotPaired || !paired -> Blocker("The Sony is not paired with Epic Shot.", Fix.PAIR)
        remote == RemoteStatus.RemoteDisabled -> Blocker("Turn on Bluetooth Rmt Ctrl in the Sony's menu.")
        remote == RemoteStatus.Connecting -> Blocker("Still connecting to the Sony.")
        remote is RemoteStatus.Failed -> Blocker("Connection problem with the Sony: ${remote.reason}", Fix.PAIR)
        else -> Blocker("The Sony is not connected. Turn it on and keep it near the phone.")
    },
)

/**
 * What the detectors are waiting for right now.
 * [strongest] is the name of the strongest signal, null when there is none. [seen] lists the recognised subjects.
 */
fun momentText(decision: Decision?, config: TriggerConfig, strongest: String?, facesOutside: Int, seen: String = ""): String {
    fun n(v: Float) = String.format(Locale.ROOT, "%.2f", v)
    return when (decision?.state) {
        null -> "Waiting for the phone camera."
        TriggerState.WARMUP -> "Getting ready."
        TriggerState.COOLDOWN -> "Just triggered. Short pause before the next one."
        TriggerState.WAITING_FOR_LOW ->
            "Same moment as the last trigger. The next one comes when the score drops below ${n(config.lowThreshold)}" +
                if (config.repeatMs > 0) " or after ${config.repeatMs / 1000} s." else "."
        TriggerState.ARMED -> when {
            decision.projected >= config.highThreshold -> "Triggered."
            facesOutside > 0 && decision.projected < config.lowThreshold ->
                "A face is outside the dashed frame, so it does not count. Move it into the frame or make the frame bigger in Settings."
            strongest == null && seen.isNotEmpty() -> "Sees $seen, but no clear face or moment yet."
            strongest == null -> "Nobody recognised in the picture yet."
            else -> "$strongest is at ${n(decision.projected)}. It needs ${n(config.highThreshold)}."
        }
    }
}
