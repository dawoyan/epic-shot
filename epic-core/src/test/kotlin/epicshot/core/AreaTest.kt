package epicshot.core

import epicshot.core.area.AreaFinder
import epicshot.core.area.AreaKeeper
import epicshot.core.area.AreaMatch
import epicshot.core.area.AreaState
import epicshot.core.area.Gray
import epicshot.core.area.TurnWatch
import epicshot.core.area.onScreen
import epicshot.core.detect.Box
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.random.Random

class AreaTest {
    /** A room full of things: rectangles of different size and brightness. */
    private fun room(seed: Int, w: Int = 400, h: Int = 300): Gray {
        val r = Random(seed)
        val p = FloatArray(w * h) { 100f }
        repeat(120) {
            val x = r.nextInt(-20, w); val y = r.nextInt(-20, h); val a = r.nextInt(8, 90); val b = r.nextInt(8, 70); val v = r.nextInt(20, 230).toFloat()
            for (j in maxOf(0, y) until minOf(h, y + b)) for (i in maxOf(0, x) until minOf(w, x + a)) p[j * w + i] = v
        }
        return Gray(w, h, p)
    }

    /** The Sony's screen with this part of the scene, in other brightness and with noise. */
    private fun screen(scene: Gray, part: Box, seed: Int = 1): Gray {
        val r = Random(seed)
        return Gray(360, 240, FloatArray(360 * 240) { i ->
            val x = ((part.left + (i % 360) / 360f * part.width) * scene.width).toInt().coerceIn(0, scene.width - 1)
            val y = ((part.top + (i / 360) / 240f * part.height) * scene.height).toInt().coerceIn(0, scene.height - 1)
            (scene.values[y * scene.width + x] / 255).pow(0.7f) * 200 + 30 + r.nextInt(-12, 13)
        })
    }

    private class Search(private val f: AreaFinder) { fun find(scene: Gray) = runBlocking { f.find(scene) } }
    private fun finder(screen: Gray) = Search(AreaFinder(screen))

    private fun overlap(a: Box, b: Box) = a.intersection(b).area.let { it / (a.area + b.area - it) }

    @Test fun findsPlaceAndSize() {
        for ((i, width) in listOf(0.25f, 0.45f, 0.7f, 0.9f).withIndex()) {
            val height = width * 400 / 1.5f / 300
            val part = Box((1 - width) * 0.8f, (1 - height) * 0.3f, (1 - width) * 0.8f + width, (1 - height) * 0.3f + height)
            val scene = room(i)
            val match = finder(screen(scene, part)).find(scene)!!
            assertTrue("$width: $match", match.sure && overlap(match.box, part) > 0.85f)
        }
    }

    @Test fun anotherRoomIsNotAccepted() {
        for (i in 0..5) assertFalse(finder(screen(room(i), Box(0.2f, 0.2f, 0.7f, 0.65f))).find(room(i + 50))?.sure == true)
    }

    @Test fun emptyOrRepeatingScenesAreNotAccepted() {
        val wall = Gray(400, 300, FloatArray(400 * 300) { 120f })
        assertFalse(finder(screen(wall, Box(0.2f, 0.2f, 0.7f, 0.65f))).find(wall)?.sure == true)
        val tiles = Gray(400, 300, FloatArray(400 * 300) { if ((it % 400 / 25 + it / 400 / 25) % 2 == 0) 60f else 180f })
        assertFalse(finder(screen(tiles, Box(0.2f, 0.2f, 0.5f, 0.47f))).find(tiles)?.sure == true)
    }

    private val area = Box(0.3f, 0.3f, 0.8f, 0.7f)
    private val good = AreaMatch(area, 0.8f, 0.3f)
    private val full = Box(0f, 0f, 1f, 1f)

    @Test fun twoEqualFindsSetTheFrame() {
        val k = AreaKeeper(0)
        assertTrue(k.wantsSearch(0))
        k.onSearched(0, 400, good)
        assertEquals(AreaState.SEARCHING, k.state)
        k.onSearched(900, 1300, AreaMatch(Box(0f, 0f, 0.3f, 0.3f), 0.8f, 0.3f))
        assertEquals("another place", AreaState.SEARCHING, k.state)
        k.onSearched(1800, 2200, good)
        k.onSearched(2700, 3100, good)
        assertEquals(AreaState.FOUND, k.state)
        assertEquals(area, k.frame)
        assertFalse(k.wantsSearch(100_000))
    }

    private fun found() = AreaKeeper(0).apply { onSearched(0, 400, good); onSearched(900, 1300, good) }

    @Test fun movingThePhoneStartsOver() {
        val k = found()
        k.onMoved(20_000)
        assertEquals(AreaState.SEARCHING, k.state)
        assertEquals("the old area is gone at once", full, k.frame)
        assertFalse("not while it still shakes", k.wantsSearch(20_500))
        k.onSearched(19_900, 20_300, good)
        k.onSearched(19_950, 20_350, good)
        assertEquals("pictures from before do not count", AreaState.SEARCHING, k.state)
        k.onSearched(21_000, 21_400, good)
        k.onSearched(21_900, 22_300, good)
        assertEquals(AreaState.FOUND, k.state)
    }

    @Test fun notFoundUsesTheWholePictureAndKeepsLooking() {
        val k = AreaKeeper(0)
        var t = 0L
        while (k.state == AreaState.SEARCHING) { if (k.wantsSearch(t)) k.onSearched(t, t + 400, AreaMatch(area, 0.3f, 0.3f)); t += 100 }
        assertTrue("$t", t in 11_000..14_000)
        assertEquals(full, k.frame)
        assertFalse(k.wantsSearch(t + 5000))
        assertTrue(k.wantsSearch(t + 11_000))
        k.onMoved(t)
        assertEquals("photos go on", AreaState.WHOLE, k.state)
        k.onSearched(t + 1000, t + 1400, good)
        assertTrue("checked again soon", k.wantsSearch(t + 2000))
        k.onSearched(t + 2000, t + 2400, good)
        assertEquals(AreaState.FOUND, k.state)
    }

    @Test fun aPhoneInTheHandDoesNotBlockPhotosForever() {
        val k = found()
        var t = 2000L
        while (k.state != AreaState.WHOLE && t < 200_000) { k.onMoved(t); k.onSearched(t + 1100, t + 1500, null); t += 2000 }
        assertTrue("$t", t in 50_000..70_000)
    }

    private fun TurnWatch.run(fromMs: Long, ms: Long, speed: Float): Boolean =
        (fromMs until fromMs + ms step 20).count { onTurn(it * 1_000_000, 0f, speed, 0f) } > 0

    @Test fun turnsAreNoticedAndShakesAreNot() {
        assertTrue("5 degrees", TurnWatch().run(0, 500, 0.18f))
        assertFalse("half an hour of sensor noise", TurnWatch().run(0, 1_800_000, 0.01f))
        val bumps = TurnWatch()
        assertFalse((0 until 20).any { bumps.run(it * 2000L, 100, 0.2f) or bumps.run(it * 2000L + 100, 100, -0.2f) or bumps.run(it * 2000L + 200, 1800, 0f) })
    }

    @Test fun frameOnTheScreen() {
        val b = Box(0.1f, 0.2f, 0.4f, 0.3f)
        fun check(l: Float, t: Float, r: Float, d: Float, box: Box) {
            assertEquals(l, box.left, 1e-4f); assertEquals(t, box.top, 1e-4f); assertEquals(r, box.right, 1e-4f); assertEquals(d, box.bottom, 1e-4f)
        }
        check(0.1f, 0.2f, 0.4f, 0.3f, b.onScreen(false, 0))
        check(0.6f, 0.2f, 0.9f, 0.3f, b.onScreen(true, 0))
        check(0.7f, 0.1f, 0.8f, 0.4f, b.onScreen(false, 1))
        check(0.6f, 0.7f, 0.9f, 0.8f, b.onScreen(false, 2))
        check(0.2f, 0.6f, 0.3f, 0.9f, b.onScreen(false, 3))
    }
}
