package app.prosensor.core.manual

import app.prosensor.core.capability.FloatSpan
import app.prosensor.core.capability.FocusDistanceQuality
import app.prosensor.core.capability.IntSpan
import app.prosensor.core.capability.LongSpan
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

data class ManualExposure(val iso: Int, val timeNs: Long)

/** The familiar third-stop values that a phone's sensor can really reach. */
object ExposureScale {
    private val ISO = listOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200,
        4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600, 32000, 40000, 51200, 64000, 80000, 102400,
    )
    private val FRACTIONS = listOf(
        32000, 25000, 20000, 16000, 12500, 10000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640,
        500, 400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
    )
    private val SECONDS = listOf(0.4, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0, 25.0, 30.0)

    fun isos(range: IntSpan): List<Int> = ISO.filter { it in range.min..range.max }.ifEmpty { listOf(range.min) }

    fun times(range: LongSpan): List<Long> =
        (FRACTIONS.map { 1_000_000_000L / it } + SECONDS.map { (it * 1e9).toLong() })
            // Phones report limits such as 99,990 ns for 1/10000 s.
            .filter { it >= range.min * 0.99 && it <= range.max * 1.01 }
            .map { it.coerceIn(range.min, range.max) }.ifEmpty { listOf(range.min) }

    /** Index of the closest value, judged in stops. */
    fun <T : Number> nearest(values: List<T>, to: Double): Int =
        values.indices.minByOrNull { abs(ln(values[it].toDouble()) - ln(to.coerceAtLeast(1.0))) } ?: 0

    /**
     * Settings for the live view. A 10 s exposure would freeze it for 10 s at a time, so the view
     * uses a shorter one and makes up the brightness with ISO as far as the sensor allows.
     */
    fun forPreview(e: ManualExposure, isoRange: IntSpan): ManualExposure {
        if (e.timeNs <= LONGEST_PREVIEW_NS) return e
        val iso = e.iso * (e.timeNs.toDouble() / LONGEST_PREVIEW_NS)
        return ManualExposure(iso.coerceIn(isoRange.min.toDouble(), isoRange.max.toDouble()).roundToInt(), LONGEST_PREVIEW_NS)
    }

    /** How many stops darker the live view is than the photo will be. */
    fun previewShortfall(e: ManualExposure, isoRange: IntSpan): Float {
        val p = forPreview(e, isoRange)
        return (ln(e.iso.toDouble() * e.timeNs / (p.iso.toDouble() * p.timeNs)) / ln(2.0)).toFloat()
    }

    private const val LONGEST_PREVIEW_NS = 1_000_000_000L / 15
}

/** Lens positions from infinity (0) to the closest focus ([STEPS]). */
class FocusScale(private val nearestDiopters: Float, private val quality: FocusDistanceQuality) {
    fun diopters(step: Int): Float = nearestDiopters * step.coerceIn(0, STEPS) / STEPS
    fun step(diopters: Float): Int = (diopters / nearestDiopters * STEPS).roundToInt().coerceIn(0, STEPS)

    /** A distance only when the phone vouches for it, otherwise a plain position on the scale. */
    fun label(step: Int): String {
        if (step <= 0) return "\u221E"
        val measured = quality == FocusDistanceQuality.APPROXIMATE || quality == FocusDistanceQuality.CALIBRATED
        if (!measured) return "$step"
        val meters = 1f / diopters(step)
        return if (meters >= 1f) String.format(Locale.US, "%.1f m", meters) else "${(meters * 100).roundToInt()} cm"
    }

    companion object { const val STEPS = 100 }
}

object KelvinScale {
    val VALUES: List<Int> = (2300..10000 step 100).toList()
    val RANGE = FloatSpan(2300f, 10000f)
}
