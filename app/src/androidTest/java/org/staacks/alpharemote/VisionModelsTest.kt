package org.staacks.alpharemote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import epicshot.core.decide.Director
import epicshot.core.decide.DirectorConfig
import epicshot.core.trigger.TriggerConfig
import epicshot.core.detect.Box
import epicshot.core.detect.Signal
import epicshot.core.taste.Taste
import epicshot.vision.SceneReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Loads the real models. The tests with photos need files/person.jpg (a smiling face, head and
 * shoulders) and files/cat.jpg in the app's storage, and are skipped without them.
 */
@RunWith(AndroidJUnit4::class)
class VisionModelsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val all = setOf(Signal.FACE, Signal.POSE, Signal.PET, Signal.PEOPLE)
    private val frame = Box.centered(0.9f)

    /** A 1280x960 picture, as from the camera, with the photo drawn [height] pixels high at the given centre. */
    private fun scene(photo: String?, height: Int = 0, x: Int = 640, y: Int = 480): Bitmap {
        val picture = Bitmap.createBitmap(1280, 960, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture).apply { drawColor(Color.rgb(120, 130, 120)) }
        if (photo != null) {
            val file = File(context.filesDir, photo)
            assumeTrue(file.exists())
            val source = BitmapFactory.decodeFile(file.path)
            val width = source.width * height / source.height
            canvas.drawBitmap(source, null, Rect(x - width / 2, y - height / 2, x + width / 2, y + height / 2), null)
        }
        return picture
    }

    private fun read(picture: Bitmap, times: Int = 5): SceneReader.Reading = SceneReader(context).use { reader ->
        val start = System.nanoTime()
        val last = (1L..times).map { reader.read(picture, it * 100, all, frame) }.last()
        Log.i("epicshot", "sees [${last.seen}] ${last.signals}, ${(System.nanoTime() - start) / 1_000_000 / times} ms")
        last
    }

    @Test fun emptyPictureHasNoSignals() = assertEquals(emptyMap<Signal, Float>(), read(scene(null)).signals)

    @Test fun smileIsFoundFromCloseToFar() {
        for (height in listOf(900, 500, 300, 200, 150)) {
            Log.i("epicshot", "person photo $height px high")
            val smile = read(scene("person.jpg", height)).signals[Signal.FACE]
            if (height >= 200) assertTrue("$height px: $smile", (smile ?: 0f) > 0.4f)
        }
    }

    @Test fun smileOutsideTheSonyFrameDoesNotCount() {
        val picture = scene("person.jpg", 400, x = 200)
        SceneReader(context).use { r ->
            assertTrue(r.read(picture, 100, all, Box.centered(0.4f)).signals[Signal.FACE] == null)
            assertTrue(r.read(picture, 200, all, Box.centered(1f)).signals[Signal.FACE] != null)
        }
    }

    @Test fun twoPeopleLookingAtTheCamera() {
        val picture = scene("person.jpg", 500, x = 400)
        Canvas(picture).drawBitmap(scene("person.jpg", 500, x = 880), Rect(640, 0, 1280, 960), Rect(640, 0, 1280, 960), null)
        val group = read(picture).signals[Signal.PEOPLE] ?: 0f
        assertTrue("$group", group > 0.7f)
        assertEquals(null, read(scene("person.jpg", 500)).signals[Signal.PEOPLE])
    }

    @Test fun petPosition() {
        val good = read(scene("cat.jpg", 500)).signals[Signal.PET] ?: 0f
        val far = read(scene("cat.jpg", 110)).signals[Signal.PET] ?: 0f
        val cut = read(scene("cat.jpg", 700, x = 0)).signals[Signal.PET] ?: 0f
        assertTrue("good $good, far $far, cut $cut", good > 0.7f && far < 0.3f && cut < 0.3f)
    }

    /** Four seconds of each scene at 10 pictures per second, with the choices the app makes when nothing is rated and Gemma is off. */
    @Test fun modelsRunOnlyWhenNeeded() {
        val scenes = mapOf(
            "nobody" to scene(null), "person" to scene("person.jpg", 500), "cat" to scene("cat.jpg", 500),
        )
        for ((name, picture) in scenes) SceneReader(context).use { reader ->
            val director = Director(DirectorConfig(TriggerConfig(), all))
            val nothingRated = Taste(emptyList(), emptyList())
            fun read(i: Int) = reader.read(picture, i * 100L, all, frame) {
                director.needsLook(it.timeMs, it.signals, nothingRated, gemmaFree = false, gemmaSaidYes = false)
            }
            repeat(5) { read(it) }
            val poses = reader.times["Pose"]?.count ?: 0
            val start = System.nanoTime()
            for (i in 5 until 45) read(i)
            Log.i("epicshot", "speed $name: ${(System.nanoTime() - start) / 40_000_000} ms per picture, ${reader.times}")
            val poseRuns = (reader.times["Pose"]?.count ?: 0) - poses
            if (name == "person") assertEquals(40, poseRuns) else assertTrue("$name: $poseRuns", poseRuns in 4..5)
            assertEquals("no fingerprint", null, reader.times["Fingerprint"])
        }
    }
}
