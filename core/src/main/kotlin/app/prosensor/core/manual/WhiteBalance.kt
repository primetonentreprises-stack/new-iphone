package app.prosensor.core.manual

/** Multipliers applied to the sensor's red and blue, with green as 1. */
data class ColorGains(val red: Float, val blue: Float)

/**
 * The sensor's factory color data: how it sees a known color under two reference lights.
 * Each matrix has 9 numbers in rows, and converts CIE XYZ to the sensor's own red, green and blue.
 */
data class ColorCalibration(val kelvin1: Float, val matrix1: List<Float>, val kelvin2: Float, val matrix2: List<Float>) {
    companion object {
        /** Stands in when a phone reports no color data. Only ratios are used, so a typical sensor will do. */
        val GENERIC = listOf(3.2406f, -1.5372f, -0.4986f, -0.9689f, 1.8758f, 0.0415f, 0.0557f, -0.2040f, 1.0570f)
            .let { ColorCalibration(2856f, it, 6504f, it) }
    }
}

/**
 * Turns a color temperature into gains for one particular sensor.
 *
 * Working out absolute gains from factory data alone makes the picture jump in color, because the
 * phone's own tuning differs from it. So the phone's last automatic result is the starting point,
 * and the factory data supplies only the change from there.
 */
class WhiteBalance(private val calibration: ColorCalibration = ColorCalibration.GENERIC) {

    /** The color temperature that best explains the gains automatic white balance chose. */
    fun estimateKelvin(auto: ColorGains): Int {
        val target = auto.red / auto.blue
        var low = 2000f; var high = 12000f
        repeat(24) {
            val mid = (low + high) / 2
            val g = theoretical(mid)
            if (g.red / g.blue < target) low = mid else high = mid
        }
        return ((low + high) / 2 / 100).toInt() * 100
    }

    fun gains(kelvin: Int, auto: ColorGains): ColorGains {
        val from = theoretical(estimateKelvin(auto).toFloat())
        val to = theoretical(kelvin.toFloat())
        return ColorGains(
            (auto.red * to.red / from.red).coerceIn(0.2f, 8f),
            (auto.blue * to.blue / from.blue).coerceIn(0.2f, 8f),
        )
    }

    private fun theoretical(kelvin: Float): ColorGains {
        val (x, y) = whitePoint(kelvin.toDouble())
        val xyz = doubleArrayOf(x / y, 1.0, (1 - x - y) / y)
        val m = matrixAt(kelvin)
        fun channel(row: Int) = (0..2).sumOf { m[row * 3 + it] * xyz[it] }.coerceAtLeast(0.02)
        val green = channel(1)
        return ColorGains((green / channel(0)).toFloat(), (green / channel(2)).toFloat())
    }

    /** Blends the two factory matrices by inverse temperature, as the DNG standard does. */
    private fun matrixAt(kelvin: Float): DoubleArray {
        val c = calibration
        if (c.kelvin1 == c.kelvin2) return DoubleArray(9) { c.matrix1[it].toDouble() }
        val weight = ((1.0 / kelvin - 1.0 / c.kelvin2) / (1.0 / c.kelvin1 - 1.0 / c.kelvin2)).coerceIn(0.0, 1.0)
        return DoubleArray(9) { c.matrix1[it] * weight + c.matrix2[it] * (1 - weight) }
    }

    /** Color of a glowing body at this temperature (Kim et al. approximation, 1667 K to 25000 K). */
    private fun whitePoint(t: Double): Pair<Double, Double> {
        val x = if (t < 4000) -0.2661239e9 / (t * t * t) - 0.2343589e6 / (t * t) + 0.8776956e3 / t + 0.179910
        else -3.0258469e9 / (t * t * t) + 2.1070379e6 / (t * t) + 0.2226347e3 / t + 0.240390
        val y = when {
            t < 2222 -> -1.1063814 * x * x * x - 1.34811020 * x * x + 2.18555832 * x - 0.20219683
            t < 4000 -> -0.9549476 * x * x * x - 1.37418593 * x * x + 2.09137015 * x - 0.16748867
            else -> 3.0817580 * x * x * x - 5.87338670 * x * x + 3.75112997 * x - 0.37001483
        }
        return x to y
    }
}
