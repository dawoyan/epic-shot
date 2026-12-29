package org.staacks.alpharemote.camera

import android.content.Context
import org.staacks.alpharemote.R
import java.io.Serializable
import kotlin.math.roundToInt

data class CameraAction (
    val toggle: Boolean,
    val selftimer: Float?,
    val duration: Float?,
    val step: Float?,
    val preset: CameraActionPreset
) : Serializable {
    private fun applyStepToStepList(list: List<CameraActionStep>): List<CameraActionStep> {
        return list.map {
            if (it is CAJog && it.step == (-1).toByte()) {
                it.copy(step = (((step ?: 0.5f) * (it.jog.maxStep - it.jog.minStep)).roundToInt() + it.jog.minStep).toByte())
            } else {
                it
            }
        }
    }

    fun getPressStepList(context: Context): List<CameraActionStep> {
        return if (selftimer != null) {
            val label = context.getString(R.string.self_timer)
            listOf(CACountdown(label, selftimer)) + applyStepToStepList(preset.template.press)
        } else {
            applyStepToStepList(preset.template.press)
        }
    }

    fun getReleaseStepList(): List<CameraActionStep> {
        return applyStepToStepList(preset.template.release)
    }

    fun getClickStepList(context: Context): List<CameraActionStep> {
        return if (duration != null) {
            val label = context.getString(R.string.hold_button)
            getPressStepList(context) + listOf(CACountdown(label, duration, measuresHold = true)) + getReleaseStepList()
        } else {
            getPressStepList(context) + getReleaseStepList()
        }
    }
}

data class CameraActionTemplate (
    val press: List<CameraActionStep> = emptyList(),    // List of actions when the button is pressed
    val release: List<CameraActionStep> = emptyList(),  // List of actions when the button is released
    val referenceButton: ButtonCode? = null,            // The state of this button determines whether the icon is shown as pressed and whether a toggle action is a press or release
    val referenceJog: JogCode? = null                   // Same as reference button, but for jogs
)

enum class CameraActionPreset(val template: CameraActionTemplate) {
    STOP(CameraActionTemplate(
        listOf(), listOf()
    )),
    SHUTTER_HALF(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.SHUTTER_HALF)),
        release = listOf(CAButton(false, ButtonCode.SHUTTER_HALF)),
        referenceButton = ButtonCode.SHUTTER_HALF
    )),
    SHUTTER(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.SHUTTER_HALF),
                CAButton(true, ButtonCode.SHUTTER_FULL)),
        release = listOf(CAButton(false, ButtonCode.SHUTTER_FULL),
                CAButton(false, ButtonCode.SHUTTER_HALF)),
        referenceButton = ButtonCode.SHUTTER_FULL
    )),
    TRIGGER_ONCE(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.SHUTTER_HALF),
                CAButton(true, ButtonCode.SHUTTER_FULL),
                CAWaitFor(WaitTarget.SHUTTER),
                CAButton(false, ButtonCode.SHUTTER_FULL),
                CAButton(false, ButtonCode.SHUTTER_HALF)),
        referenceButton = ButtonCode.SHUTTER_FULL
    )),
    TRIGGER_ON_FOCUS(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.SHUTTER_HALF),
            CAWaitFor(WaitTarget.FOCUS),
            CAButton(true, ButtonCode.SHUTTER_FULL)),
        release = listOf(CAButton(false, ButtonCode.SHUTTER_FULL),
            CAButton(false, ButtonCode.SHUTTER_HALF)),
        referenceButton = ButtonCode.SHUTTER_FULL
    )),
    RECORD(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.RECORD)),
        release = listOf(CAButton(false, ButtonCode.RECORD)),
        referenceButton = ButtonCode.RECORD
    )),
    AF_ON(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.AF_ON)),
        release = listOf(CAButton(false, ButtonCode.AF_ON)),
        referenceButton = ButtonCode.AF_ON
    )),
    C1(CameraActionTemplate(
        press = listOf(CAButton(true, ButtonCode.C1)),
        release = listOf(CAButton(false, ButtonCode.C1)),
        referenceButton = ButtonCode.C1
    )),
    ZOOM_IN(CameraActionTemplate(
        press = listOf(CAJog(true, -1, JogCode.ZOOM_IN)),
        release = listOf(CAJog(false, -1, JogCode.ZOOM_IN)),
        referenceJog = JogCode.ZOOM_IN
    )),
    ZOOM_OUT(CameraActionTemplate(
        press = listOf(CAJog(true, -1, JogCode.ZOOM_OUT)),
        release = listOf(CAJog(false, -1, JogCode.ZOOM_OUT)),
        referenceJog = JogCode.ZOOM_OUT
    )),
    FOCUS_FAR(CameraActionTemplate(
        press = listOf(CAJog(true, -1, JogCode.FOCUS_FAR)),
        release = listOf(CAJog(false, -1, JogCode.FOCUS_FAR)),
        referenceJog = JogCode.FOCUS_FAR
    )),
    FOCUS_NEAR(CameraActionTemplate(
        press = listOf(CAJog(true, -1, JogCode.FOCUS_NEAR)),
        release = listOf(CAJog(false, -1, JogCode.FOCUS_NEAR)),
        referenceJog = JogCode.FOCUS_NEAR
    ))
}