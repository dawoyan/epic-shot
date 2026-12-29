package epicshot.core.area

import epicshot.core.detect.Box
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A picture in shades of grey, row by row. */
class Gray(val width: Int, val height: Int, val values: FloatArray) {
    init { require(values.size == width * height) }

    /** Smaller by averaging, so fine patterns of a photographed screen disappear. */
    fun scaled(w: Int, h: Int): Gray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = y * height / h
            val y1 = max(y0 + 1, (y + 1) * height / h)
            for (x in 0 until w) {
                val x0 = x * width / w
                val x1 = max(x0 + 1, (x + 1) * width / w)
                var sum = 0f
                for (v in y0 until y1) for (u in x0 until x1) sum += values[v * width + u]
                out[y * w + x] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        return Gray(w, h, out)
    }

    fun rotated(degrees: Float): Gray {
        if (degrees == 0f) return this
        val c = cos(degrees * PI / 180).toFloat()
        val s = sin(degrees * PI / 180).toFloat()
        val cx = (width - 1) / 2f
        val cy = (height - 1) / 2f
        return Gray(width, height, FloatArray(width * height) { i ->
            val dx = i % width - cx
            val dy = i / width - cy
            val x = (cx + dx * c + dy * s).coerceIn(0f, width - 1f)
            val y = (cy - dx * s + dy * c).coerceIn(0f, height - 1f)
            val x0 = min(x.toInt(), width - 2)
            val y0 = min(y.toInt(), height - 2)
            val fx = x - x0
            val fy = y - y0
            val at = y0 * width + x0
            (values[at] * (1 - fx) + values[at + 1] * fx) * (1 - fy) + (values[at + width] * (1 - fx) + values[at + width + 1] * fx) * fy
        })
    }
}

/** [box] in shares of the scene. It can reach beyond it when the Sony sees more than the phone. */
data class AreaMatch(val box: Box, val score: Float, val rival: Float) {
    /** Clear enough to use. A wrong area would silently cost photos, so doubt counts as not found. */
    val sure get() = score >= MIN_SCORE && score >= rival * (if (score >= CLEAR_SCORE) CLEAR_LEAD else MIN_LEAD)

    companion object {
        /** In tests with made-up screen photos, wrong areas reached 0.54. */
        const val MIN_SCORE = 0.55f
        const val MIN_LEAD = 1.25f
        /** Such a good match may have a closer second place, as in a landscape with similar hills. */
        const val CLEAR_SCORE = 0.75f
        const val CLEAR_LEAD = 1.1f
    }
}

/**
 * Finds which part of the phone's picture the Sony shows. It compares edges and not brightness,
 * because a photographed screen has other colours and contrast. Phone and Sony must stand side by
 * side and look the same way.
 */
class AreaFinder(sony: Gray) {
    // In this size a few degrees do not matter.
    private val coarse = Edges(sized(sony, COARSE_PIXELS))
    private val fine = FINE_ANGLES.map { Edges(sized(sony, FINE_PIXELS).rotated(it)) }
    private val aspect = sony.width.toFloat() / sony.height

    private class Spot(val share: Float, val x: Float, val y: Float, val score: Float)

    /** Takes a while, so it uses several threads. */
    suspend fun find(scene: Gray): AreaMatch? = coroutineScope {
        val steps = (ln(MAX_SHARE / MIN_SHARE) / ln(STEP)).toInt()
        val found = (0..steps).map { i ->
            async {
                val share = MIN_SHARE * STEP.pow(i)
                val edges = sceneFor(scene, share, coarse)
                best(edges, coarse, share, 2, -coarse.width * 3 / 10, -coarse.height * 3 / 10, edges.width, edges.height, PER_SIZE)
            }
        }.awaitAll().flatten()
        val refined = found.sortedByDescending { it.score }.take(CANDIDATES).map { async { refine(scene, it) } }.awaitAll().filterNotNull()
        val top = refined.maxByOrNull { it.score } ?: return@coroutineScope null
        val rival = (refined + found).filter { !same(it, top, scene) }.maxOfOrNull { it.score } ?: 0f
        val height = top.share * scene.width / aspect / scene.height
        AreaMatch(Box(top.x, top.y, top.x + top.share, top.y + height), top.score, rival)
    }

    private fun refine(scene: Gray, near: Spot): Spot? = (-3..3).mapNotNull { i ->
        val share = near.share * (1 + i * 0.02f)
        val edges = sceneFor(scene, share, fine[0])
        val height = near.share * scene.width / aspect / scene.height
        val newHeight = share * scene.width / aspect / scene.height
        val x = ((near.x + (near.share - share) / 2) * edges.width).roundToInt()
        val y = ((near.y + (height - newHeight) / 2) * edges.height).roundToInt()
        fine.flatMap { best(edges, it, share, 1, x - 4, y - 4, x + 5, y + 5, 1) }.maxByOrNull { it.score }
    }.maxByOrNull { it.score }

    private fun same(a: Spot, b: Spot, scene: Gray): Boolean {
        val down = scene.width / aspect / scene.height
        return abs(a.x + a.share / 2 - b.x - b.share / 2) < b.share * SAME &&
            abs(a.y + a.share * down / 2 - b.y - b.share * down / 2) < b.share * down * SAME
    }

    /** The scene in the size at which the Sony's picture would cover [share] of it. */
    private fun sceneFor(scene: Gray, share: Float, part: Edges): Edges {
        val w = max(8, (part.width / share).roundToInt())
        return Edges(scene.scaled(w, max(8, w * scene.height / scene.width)))
    }

    private fun best(scene: Edges, part: Edges, share: Float, step: Int, x0: Int, y0: Int, x1: Int, y1: Int, count: Int): List<Spot> {
        val columns = (x1 - x0 + step - 1) / step
        val rows = (y1 - y0 + step - 1) / step
        val scores = FloatArray(columns * rows) { compare(scene, part, x0 + it % columns * step, y0 + it / columns * step) }
        return buildList {
            repeat(count) {
                val top = scores.indices.maxByOrNull { scores[it] }?.takeIf { scores[it] > 0f } ?: return@buildList
                val column = top % columns
                val row = top / columns
                add(Spot(share, (x0 + column * step).toFloat() / scene.width, (y0 + row * step).toFloat() / scene.height, scores[top]))
                // The places right beside it are the same find.
                for (i in scores.indices)
                    if (abs(i % columns - column) * step < part.width * SAME && abs(i / columns - row) * step < part.height * SAME) scores[i] = 0f
            }
        }
    }

    /** -1..1, how well the edges agree where the two overlap. */
    private fun compare(scene: Edges, part: Edges, x: Int, y: Int): Float {
        val left = max(0, -x)
        val top = max(0, -y)
        val right = min(part.width, scene.width - x)
        val bottom = min(part.height, scene.height - y)
        if (right <= left || bottom <= top || (right - left) * (bottom - top) < part.width * part.height * MIN_OVERLAP) return 0f
        val own = part.energy(left, top, right, bottom)
        val other = scene.energy(x + left, y + top, x + right, y + bottom)
        if (own < 1e-3f || other < 1e-3f) return 0f
        var sum = 0f
        val px = part.dx; val py = part.dy; val sx = scene.dx; val sy = scene.dy
        for (v in top until bottom) {
            var i = v * part.width + left
            var j = (y + v) * scene.width + x + left
            for (u in left until right) {
                sum += px[i] * sx[j] + py[i] * sy[j]
                i++
                j++
            }
        }
        return sum / sqrt(own * other)
    }

    /** Edge directions, evened out so that one hard edge does not outweigh the rest of the picture. */
    private class Edges(picture: Gray) {
        val width = picture.width
        val height = picture.height
        val dx = FloatArray(width * height)
        val dy = FloatArray(width * height)
        private val sums = DoubleArray((width + 1) * (height + 1))

        init {
            val p = picture.values
            for (y in 1 until height - 1) for (x in 1 until width - 1) {
                val i = y * width + x
                dx[i] = p[i + 1] - p[i - 1]
                dy[i] = p[i + width] - p[i - width]
            }
            fill { sqrt(dx[it] * dx[it] + dy[it] * dy[it]) }
            val usual = energy(0, 0, width, height) / (width * height)
            val local = FloatArray(width * height) { i ->
                val x = i % width
                val y = i / width
                val l = max(0, x - AROUND); val t = max(0, y - AROUND)
                val r = min(width, x + AROUND + 1); val b = min(height, y + AROUND + 1)
                energy(l, t, r, b) / ((r - l) * (b - t)) + usual * 0.5f + NOISE
            }
            for (i in dx.indices) { dx[i] /= local[i]; dy[i] /= local[i] }
            fill { dx[it] * dx[it] + dy[it] * dy[it] }
        }

        private inline fun fill(value: (Int) -> Float) {
            for (y in 0 until height) {
                var row = 0.0
                for (x in 0 until width) {
                    row += value(y * width + x)
                    sums[(y + 1) * (width + 1) + x + 1] = sums[y * (width + 1) + x + 1] + row
                }
            }
        }

        fun energy(l: Int, t: Int, r: Int, b: Int): Float {
            val w = width + 1
            return (sums[b * w + r] - sums[t * w + r] - sums[b * w + l] + sums[t * w + l]).toFloat()
        }
    }

    private companion object {
        /** How much of the phone picture's width the Sony may cover. More than 1 when it sees more than the phone. */
        const val MIN_SHARE = 0.15f
        const val MAX_SHARE = 1.4f
        const val STEP = 1.07f
        const val MIN_OVERLAP = 0.7f
        const val COARSE_PIXELS = 700
        const val FINE_PIXELS = 2000
        const val CANDIDATES = 6
        /** Best places to keep for each size. */
        const val PER_SIZE = 3
        /** Closer than this share of the width, two finds are the same place. */
        const val SAME = 0.2f
        const val AROUND = 5
        /** Smaller changes of brightness (0..255) are not edges. */
        const val NOISE = 1f
        /** The two rarely stand exactly level. */
        val FINE_ANGLES = listOf(0f, -5f, -2.5f, 2.5f, 5f)

        fun sized(picture: Gray, pixels: Int): Gray {
            val f = sqrt(pixels.toFloat() / (picture.width * picture.height))
            return picture.scaled(max(8, (picture.width * f).roundToInt()), max(8, (picture.height * f).roundToInt()))
        }
    }
}
