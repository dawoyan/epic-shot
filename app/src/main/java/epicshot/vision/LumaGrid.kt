package epicshot.vision

import androidx.camera.core.ImageProxy
import epicshot.core.detect.LumaFrame

/** Averages the brightness plane into a small grid, which also removes most sensor noise. */
fun ImageProxy.toLumaFrame(timeMs: Long, gridWidth: Int = 64, gridHeight: Int = 48): LumaFrame {
    val plane = planes[0]
    val buffer = plane.buffer
    val out = FloatArray(gridWidth * gridHeight)
    for (gy in 0 until gridHeight) {
        val y0 = gy * height / gridHeight
        val y1 = (gy + 1) * height / gridHeight
        for (gx in 0 until gridWidth) {
            val x0 = gx * width / gridWidth
            val x1 = (gx + 1) * width / gridWidth
            var sum = 0
            var count = 0
            for (y in y0 until y1 step 2) for (x in x0 until x1 step 2) {
                sum += buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xff
                count++
            }
            out[gy * gridWidth + gx] = if (count == 0) 0f else sum.toFloat() / count
        }
    }
    return LumaFrame(timeMs, gridWidth, gridHeight, out)
}
