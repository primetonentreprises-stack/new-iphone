package app.prosensor.core

import app.prosensor.core.capability.*
import org.junit.Assert.*
import org.junit.Test

class CapabilityTest {
    @Test fun `flagship lenses are found inside the logical camera`() {
        val lenses = LensClassifier.classify(Phones.flagship, Facing.BACK)
        assertEquals(listOf(LensRole.ULTRAWIDE, LensRole.MAIN, LensRole.LONG_TELEPHOTO), lenses.map { it.role })
        assertEquals(listOf(0.5f, 1f, 5f), lenses.map { it.magnification })
        assertTrue(lenses.all { it.openId == "0" && it.viaLogicalZoom })
        assertEquals(listOf("3", "2", "4"), lenses.map { it.physicalId })
    }

    @Test fun `separately opened lenses keep their own camera id`() {
        val lenses = LensClassifier.classify(Phones.separateLenses, Facing.BACK)
        assertEquals(listOf("2", "0", "3"), lenses.map { it.openId })
        assertTrue(lenses.none { it.viaLogicalZoom })
    }

    @Test fun `depth helper sensor is not offered as a lens`() {
        assertEquals(1, LensClassifier.classify(Phones.basic, Facing.BACK).size)
    }

    @Test fun `physical lens outside the zoom range is not claimed`() {
        val d = Phones.flagship.copy(cameras = Phones.flagship.cameras.map { if (it.id == "0") it.copy(zoomRatioRange = FloatSpan(1f, 4f)) else it })
        assertEquals(listOf(LensRole.MAIN), LensClassifier.classify(d, Facing.BACK).map { it.role })
    }

    @Test fun `missing sensor size never invents a lens`() {
        val d = DeviceProfile("T", "T", "14", 34, listOf(Phones.camera("0", 6f), Phones.camera("2", 3f).copy(sensorSizeMm = null)))
        assertEquals(1, LensClassifier.classify(d, Facing.BACK).size)
    }

    @Test fun `35mm equivalent uses only the active part of the sensor`() {
        val c = Phones.camera("0", 6f)
        assertEquals(6f * 43.27f / 10f, c.equivalentFocalLengthMm!!, 0.01f)
        assertEquals(2 * 6f * 43.27f / 10f, c.copy(pixelArray = SizePx(8000, 6000)).equivalentFocalLengthMm!!, 0.01f)
    }

    @Test fun `every feature gets a verdict with an explanation on every phone`() {
        listOf(Phones.flagship, Phones.separateLenses, Phones.basic, DeviceProfile("T", "None", "10", 29, emptyList())).forEach { d ->
            val r = CapabilityEngine.assess(d)
            assertEquals(Feature.entries, r.features.map { it.feature })
            assertTrue(r.features.all { it.detail.isNotBlank() })
        }
    }

    @Test fun `flagship verdicts`() {
        val r = CapabilityEngine.assess(Phones.flagship)
        listOf(Feature.RAW, Feature.HEIF, Feature.ULTRAWIDE, Feature.TELEPHOTO, Feature.SEAMLESS_ZOOM, Feature.MANUAL_EXPOSURE,
            Feature.VIDEO_4K, Feature.HIGH_FRAME_RATE, Feature.VENDOR_NIGHT, Feature.CLOSE_FOCUS).forEach { assertTrue("$it", r.supports(it)) }
        listOf(Feature.VIDEO_8K, Feature.VENDOR_HDR, Feature.ULTRA_HDR, Feature.TEN_BIT_VIDEO, Feature.HIGH_RESOLUTION)
            .forEach { assertEquals("$it", Support.UNSUPPORTED, r.result(it).support) }
        assertEquals("ISO 50 to 6400, 1/10000 s to 16 s.", r.result(Feature.MANUAL_EXPOSURE).detail)
        assertEquals("Focuses as close as 3.0 cm.", r.result(Feature.CLOSE_FOCUS).detail)
        assertEquals("-2.0 to +2.0 EV.", r.result(Feature.EXPOSURE_COMPENSATION).detail)
    }

    @Test fun `basic phone gets alternatives instead of false claims`() {
        val r = CapabilityEngine.assess(Phones.basic)
        assertEquals(Support.UNSUPPORTED, r.result(Feature.RAW).support)
        assertEquals(Support.ALTERNATIVE, r.result(Feature.MANUAL_EXPOSURE).support)
        assertEquals(Support.ALTERNATIVE, r.result(Feature.HEIF).support)
        assertTrue(r.result(Feature.VENDOR_NIGHT).detail.startsWith("Needs Android 12"))
    }

    @Test fun `uncalibrated focus distance is not turned into centimetres`() {
        val c = Phones.camera("0", 6f).copy(minFocusDistanceDiopters = 30f, focusDistanceQuality = FocusDistanceQuality.UNCALIBRATED)
        assertFalse(CapabilityEngine.assess(DeviceProfile("T", "T", "14", 34, listOf(c))).supports(Feature.CLOSE_FOCUS))
    }

    @Test fun `manual focus claims no distance without calibration`() {
        val c = Phones.flagship.camera("0")!!.copy(minFocusDistanceDiopters = 10f, focusDistanceQuality = FocusDistanceQuality.UNCALIBRATED)
        val r = CapabilityEngine.assess(DeviceProfile("INFINIX", "Infinix X6728B", "15", 35, listOf(c)))
        assertTrue(r.supports(Feature.MANUAL_FOCUS)); assertFalse(r.result(Feature.MANUAL_FOCUS).detail.contains("cm"))
        assertEquals("Infinix X6728B", r.device.displayName)
    }

    @Test fun `video needs camera, exposure range and encoder to agree`() {
        val modes = VideoModeResolver.resolve(Phones.flagship.camera("0")!!, Phones.flagship.encoders)
        val uhd = modes.filter { it.size == SizePx(3840, 2160) }
        assertEquals(setOf("video/hevc"), uhd.first { it.fps == 60 }.mimes)
        assertEquals(setOf("video/hevc", "video/avc"), uhd.first { it.fps == 30 }.mimes)
        assertTrue("24 fps through manual timing", uhd.any { it.fps == 24 })
        assertTrue("50 fps lies inside no range", uhd.none { it.fps == 50 })
        assertTrue(modes.any { it.highSpeed && it.fps == 240 })
        assertTrue(VideoModeResolver.resolve(Phones.flagship.camera("0")!!, emptyList()).isEmpty())
    }

    @Test fun `labels read naturally`() {
        assertEquals("0.5x", CapabilityEngine.zoomLabel(0.5f)); assertEquals("0.6x", CapabilityEngine.zoomLabel(0.58f))
        assertEquals("3x", CapabilityEngine.zoomLabel(2.98f)); assertEquals("1/50 s", CapabilityEngine.shutter(20_000_000))
    }

    @Test fun `shared report lists every camera and unreadable ones`() {
        val t = ReportText.build(CapabilityEngine.assess(Phones.flagship.copy(unreadable = mapOf("7" to "denied"))))
        Phones.flagship.cameras.forEach { assertTrue(t.contains("Camera ${it.id} ")) }
        assertTrue(t.contains("Camera 7 could not be read: denied"))
    }
}
