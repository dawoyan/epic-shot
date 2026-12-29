package org.staacks.alpharemote

import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** These only appear with a connected camera, so a mistake in them would not show up without one. */
@RunWith(AndroidJUnit4::class)
class LayoutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val themed = ContextThemeWrapper(context, R.style.Theme_BluetoothRemoteForSonyCameras)

    private fun measured(view: View) = view.apply {
        measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    @Test fun cameraNotificationCanBeShown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = measured(RemoteViews(context.packageName, R.layout.notification_controls).apply(context, FrameLayout(context)))
            assertTrue("${view.height}", view.height > 0)
        }
    }

    @Test fun manualRemoteCanBeShown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertTrue(measured(LayoutInflater.from(themed).inflate(R.layout.advanced_controls_drawer, FrameLayout(themed), false)).height > 0)
        }
    }
}
