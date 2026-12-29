package org.staacks.alpharemote

import org.junit.Assert.assertEquals
import org.junit.Test
import org.staacks.alpharemote.camera.ButtonCode
import org.staacks.alpharemote.camera.CAButton
import org.staacks.alpharemote.camera.CAWaitFor
import org.staacks.alpharemote.camera.CameraAction
import org.staacks.alpharemote.camera.CameraActionPreset
import org.staacks.alpharemote.camera.WaitTarget
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

class CameraActionTest {
    /** Actions travel to the service in an Intent. */
    @Test fun survivesTheWayToTheService() {
        val original = CameraAction(true, 3f, 5f, 0.5f, CameraActionPreset.RECORD)
        val bytes = ByteArrayOutputStream().also { ObjectOutputStream(it).use { out -> out.writeObject(original) } }.toByteArray()
        assertEquals(original, ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() })
    }

    /** What Epic Shot relies on when it holds the focus and fires. */
    @Test fun buttonStepsAreUnchanged() {
        val half = CameraActionPreset.SHUTTER_HALF.template
        assertEquals(listOf(CAButton(true, ButtonCode.SHUTTER_HALF)), half.press)
        assertEquals(listOf(CAButton(false, ButtonCode.SHUTTER_HALF)), half.release)
        val trigger = CameraActionPreset.TRIGGER_ON_FOCUS.template
        assertEquals(
            listOf(CAButton(true, ButtonCode.SHUTTER_HALF), CAWaitFor(WaitTarget.FOCUS), CAButton(true, ButtonCode.SHUTTER_FULL)),
            trigger.press,
        )
        assertEquals(listOf(CAButton(false, ButtonCode.SHUTTER_FULL), CAButton(false, ButtonCode.SHUTTER_HALF)), trigger.release)
    }
}
