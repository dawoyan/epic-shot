package epicshot.core.detect

/** The kinds of evidence a detector can report. Every value is normalised to 0..1. */
enum class Signal { MOTION, BURST, FACE, POSE, OBJECT, PET, PEOPLE, FUNNY, GEMMA, TASTE }

/** Brightness grid of one camera frame, row by row, values 0..255. */
class LumaFrame(val timeMs: Long, val width: Int, val height: Int, val luma: FloatArray) {
    init {
        require(luma.size == width * height) { "luma has ${luma.size} values, expected ${width * height}" }
    }
}

/** Turns a frame into signals. Implementations keep their own history and are called from one thread. */
interface Detector<F> {
    val signals: Set<Signal>
    fun analyze(frame: F): Map<Signal, Float>
    fun reset()
}
