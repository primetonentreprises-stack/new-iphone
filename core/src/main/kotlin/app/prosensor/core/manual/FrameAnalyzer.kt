package app.prosensor.core.manual

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/** [histogram] runs from black to white, scaled so that its tallest bar between the two ends is 1. */
class FrameStats(val histogram: FloatArray, /** Stops brighter or darker than a normal exposure. */ val meterEv: Float, val clipped: Float)

/**
 * Measures the live picture and marks sharp edges and blown highlights on it.
 *
 * It keeps its buffers between frames, since new ones ten times a second would cause stutter.
 */
class FrameAnalyzer(private val width: Int, private val height: Int) {
    private val luma = IntArray(width * height)
    /** Transparent except for the marks, in ARGB. Valid until the next call. */
    val marks = IntArray(width * height)

    /** [frame] shifts the stripes a little each time, so they cannot be mistaken for the scene. */
    fun analyze(argb: IntArray, peaking: Boolean, zebra: Boolean, frame: Int): FrameStats {
        require(argb.size >= width * height)
        val bins = IntArray(BINS)
        var weighted = 0.0; var weights = 0.0; var clipped = 0
        for (y in 0 until height) {
            val centerY = y in height / 4 until height * 3 / 4
            for (x in 0 until width) {
                val i = y * width + x
                val p = argb[i]
                // Rec. 709 brightness in whole-number arithmetic.
                val l = (54 * (p shr 16 and 0xFF) + 183 * (p shr 8 and 0xFF) + 19 * (p and 0xFF)) shr 8
                luma[i] = l
                bins[l * BINS / 256]++
                if (l >= CLIPPED_FROM) clipped++
                // The middle counts more, because that is usually where the subject is.
                val w = if (centerY && x >= width / 4 && x < width * 3 / 4) 3.0 else 1.0
                weighted += LINEAR[l] * w; weights += w
            }
        }
        if (peaking || zebra) mark(peaking, zebra, frame)
        // Pure black and pure white pile up in the end bars. Scaling to them would flatten the rest.
        val inner = (1 until BINS - 1).maxOf { bins[it] }
        val tallest = if (inner > 0) inner else bins.max().coerceAtLeast(1)
        val mean = weighted / weights
        return FrameStats(
            FloatArray(BINS) { (bins[it].toFloat() / tallest).coerceAtMost(1f) },
            log2((mean / MIDDLE_GRAY).coerceAtLeast(0.001)).toFloat().coerceIn(-METER_LIMIT, METER_LIMIT),
            clipped.toFloat() / (width * height),
        )
    }

    private fun mark(peaking: Boolean, zebra: Boolean, frame: Int) {
        marks.fill(0)
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val i = y * width + x
                val c = luma[i]
                if (zebra && c >= CLIPPED_FROM) {
                    if ((x + y + frame) % 12 < 5) marks[i] = STRIPE
                } else if (peaking) {
                    // A blurred edge is a gentle slope. A sharp one bends hard at one pixel, and this measures the bend.
                    val bend = abs(2 * c - luma[i - 1] - luma[i + 1]) + abs(2 * c - luma[i - width] - luma[i + width])
                    if (bend > SHARP_FROM) marks[i] = PEAK
                }
            }
        }
    }

    companion object {
        const val BINS = 64
        const val METER_LIMIT = 3f
        const val PEAK = 0xFF35F06B.toInt()
        const val STRIPE = 0xD9FF3B30.toInt()
        private const val CLIPPED_FROM = 250
        private const val SHARP_FROM = 44
        private const val MIDDLE_GRAY = 0.18
        private val LINEAR = DoubleArray(256) { v ->
            val s = v / 255.0
            if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
    }
}
