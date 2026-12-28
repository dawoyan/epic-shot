package epicshot.core.detect

import kotlin.math.abs

/**
 * How far a face is from a normal one, 0..1, from MediaPipe's blend shapes.
 * The ranges are first estimates: the diagnostics report contains the raw values to tune them.
 */
fun funnyFace(shape: Map<String, Float>, facing: Float): Float {
    if (facing < 0.3f) return 0f // From the side, the mouth always looks crooked.
    fun v(name: String) = shape[name] ?: 0f
    fun ramp(value: Float, from: Float, to: Float) = ((value - from) / (to - from)).coerceIn(0f, 1f)
    fun pair(name: String) = maxOf(v("${name}Left"), v("${name}Right"))
    return maxOf(
        maxOf(
            ramp(v("jawOpen"), 0.15f, 0.6f), // Speaking stays below the limit most of the time
            ramp(v("mouthFunnel"), 0.15f, 0.6f),
            ramp(v("mouthPucker"), 0.6f, 0.97f), // Relaxed lips can already read 0.5
            ramp(v("cheekPuff"), 0.1f, 0.5f),
        ),
        maxOf(
            ramp(maxOf(v("mouthLeft"), v("mouthRight")), 0.15f, 0.6f),
            ramp(maxOf(v("jawLeft"), v("jawRight")), 0.15f, 0.6f),
            ramp(pair("noseSneer"), 0.1f, 0.5f),
            ramp(abs(v("eyeBlinkLeft") - v("eyeBlinkRight")), 0.2f, 0.6f), // A wink
        ),
    )
}
