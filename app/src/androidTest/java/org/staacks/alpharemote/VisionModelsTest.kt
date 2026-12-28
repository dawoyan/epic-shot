package org.staacks.alpharemote

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import epicshot.core.detect.Signal
import epicshot.vision.createVisionModel
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Put a photo of a person facing the camera at files/person.jpg in the app's storage to run the second test. */
@RunWith(AndroidJUnit4::class)
class VisionModelsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val signals = listOf(Signal.FACE, Signal.POSE, Signal.OBJECT)

    @Test fun modelsLoadAndFindNothingInAnEmptyPicture() {
        val empty = android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888)
        signals.forEach { signal -> createVisionModel(context, signal)!!.use { assertNull("$signal", it.analyze(empty, 1)) } }
    }

    @Test fun modelsFindAPerson() {
        val file = File(context.filesDir, "person.jpg")
        assumeTrue(file.exists())
        val picture = BitmapFactory.decodeFile(file.path)
        signals.forEach { signal ->
            createVisionModel(context, signal)!!.use { model ->
                val start = System.nanoTime()
                val value = (1L..10L).map { model.analyze(picture, it * 100) }.last()
                Log.i("epicshot", "$signal = $value, ${(System.nanoTime() - start) / 10_000_000} ms per picture")
                assertNotNull("$signal", value)
            }
        }
    }
}
