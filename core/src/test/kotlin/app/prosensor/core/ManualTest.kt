package app.prosensor.core

import app.prosensor.core.capability.FocusDistanceQuality
import app.prosensor.core.capability.IntSpan
import app.prosensor.core.capability.LongSpan
import app.prosensor.core.manual.*
import org.junit.Assert.*
import org.junit.Test

class ManualTest {
    /** The ranges reported by the first real test phone, an Infinix X6728B. */
    private val iso = IntSpan(100, 16000)
    private val time = LongSpan(100_000, 30_000_000_000)

    @Test fun `scales cover the whole range and nothing outside it`() {
        val i = ExposureScale.isos(iso); val t = ExposureScale.times(time)
        assertEquals(100, i.first()); assertEquals(16000, i.last())
        assertEquals(100_000L, t.first()); assertEquals(30_000_000_000L, t.last())
        assertEquals(t.sorted().distinct(), t)
        assertTrue(ExposureScale.times(LongSpan(99_990, 200_000_000)).all { it in 99_990..200_000_000 })
        assertEquals(listOf(77), ExposureScale.isos(IntSpan(77, 78)))
    }

    @Test fun `current automatic values map to the closest step`() {
        val i = ExposureScale.isos(iso)
        assertEquals(400, i[ExposureScale.nearest(i, 413.0)])
        val t = ExposureScale.times(time)
        assertEquals(1_000_000_000L / 30, t[ExposureScale.nearest(t, 33_000_000.0)])
    }

    @Test fun `long exposures do not freeze the live view`() {
        assertEquals(ManualExposure(200, 10_000_000), ExposureScale.forPreview(ManualExposure(200, 10_000_000), iso))
        val p = ExposureScale.forPreview(ManualExposure(100, 1_000_000_000), iso)
        assertEquals(1500, p.iso); assertEquals(1_000_000_000L / 15, p.timeNs)
        assertEquals(0f, ExposureScale.previewShortfall(ManualExposure(100, 1_000_000_000), iso), 0.01f)
        assertTrue(ExposureScale.previewShortfall(ManualExposure(1600, 30_000_000_000), iso) > 5f)
    }

    @Test fun `focus shows distances only when the phone vouches for them`() {
        val honest = FocusScale(10f, FocusDistanceQuality.CALIBRATED); val vague = FocusScale(10f, FocusDistanceQuality.UNCALIBRATED)
        assertEquals("\u221E", vague.label(0)); assertEquals("50", vague.label(50))
        assertEquals("20 cm", honest.label(50)); assertEquals("1.0 m", honest.label(10))
        assertEquals(37, honest.step(honest.diopters(37)))
    }

    @Test fun `warmer setting means more red and less blue`() {
        val wb = WhiteBalance(); val auto = ColorGains(1.9f, 1.8f)
        val steps = KelvinScale.VALUES.map { wb.gains(it, auto) }
        steps.zipWithNext { a, b -> assertTrue(b.red >= a.red - 1e-3f && b.blue <= a.blue + 1e-3f) }
        assertTrue(steps.last().red / steps.first().red > 1.5f)
    }

    @Test fun `leaving automatic does not make the color jump`() {
        val wb = WhiteBalance(ColorCalibration(
            2856f, listOf(1.10f, -0.42f, -0.10f, -0.45f, 1.35f, 0.10f, -0.05f, 0.20f, 0.55f),
            6504f, listOf(0.85f, -0.25f, -0.08f, -0.50f, 1.40f, 0.12f, -0.10f, 0.25f, 0.60f)))
        listOf(ColorGains(1.3f, 2.4f), ColorGains(2.0f, 1.6f)).forEach { auto ->
            val same = wb.gains(wb.estimateKelvin(auto), auto)
            assertEquals(auto.red, same.red, 0.01f); assertEquals(auto.blue, same.blue, 0.01f)
        }
        assertTrue(wb.estimateKelvin(ColorGains(1.3f, 2.4f)) < wb.estimateKelvin(ColorGains(2.0f, 1.6f)))
    }

    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test fun `meter reads zero for middle gray and moves by stops`() {
        val a = FrameAnalyzer(40, 40)
        assertEquals(0f, a.analyze(IntArray(1600) { gray(118) }, false, false, 0).meterEv, 0.1f)
        assertTrue(a.analyze(IntArray(1600) { gray(84) }, false, false, 0).meterEv in -1.2f..-0.8f)
        assertEquals(-3f, a.analyze(IntArray(1600) { gray(0) }, false, false, 0).meterEv, 0f)
    }

    @Test fun `histogram puts black left and white right`() {
        val s = FrameAnalyzer(10, 10).analyze(IntArray(100) { if (it < 25) gray(0) else gray(255) }, false, false, 0)
        assertEquals(1f, s.histogram.last(), 0f); assertEquals(25f / 75, s.histogram.first(), 0.01f); assertEquals(0.75f, s.clipped, 0.001f)
    }

    @Test fun `a white sky does not flatten the histogram`() {
        val s = FrameAnalyzer(10, 10).analyze(IntArray(100) { if (it < 90) gray(255) else gray(100) }, false, false, 0)
        assertEquals(1f, s.histogram[100 * 64 / 256], 0f); assertEquals(1f, s.histogram.last(), 0f)
    }

    @Test fun `peaking marks a sharp edge but not a soft one`() {
        val a = FrameAnalyzer(64, 16)
        fun marked(f: (Int) -> Int): Int { a.analyze(IntArray(64 * 16) { gray(f(it % 64)) }, true, false, 0); return a.marks.count { it != 0 } }
        assertTrue(marked { if (it < 32) 40 else 200 } > 0)
        assertEquals(0, marked { (40 + it * 2.5).toInt() })
    }

    @Test fun `zebra marks only blown areas, as stripes`() {
        val a = FrameAnalyzer(48, 48)
        a.analyze(IntArray(48 * 48) { if (it % 48 < 24) gray(255) else gray(200) }, false, true, 0)
        val bright = (0 until 48 * 48).filter { it % 48 < 24 }.count { a.marks[it] != 0 }
        assertTrue(bright in 300..600); assertTrue((0 until 48 * 48).filter { it % 48 >= 24 }.all { a.marks[it] == 0 })
    }
}
