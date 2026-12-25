package app.prosensor.core

import app.prosensor.core.capability.*
import app.prosensor.core.stream.*
import app.prosensor.core.zoom.*
import org.junit.Assert.*
import org.junit.Test

class ZoomAndStreamTest {
    private val flagship = ZoomPlanner(Phones.flagship, Facing.BACK)
    private val separate = ZoomPlanner(Phones.separateLenses, Facing.BACK)
    private val basic = ZoomPlanner(Phones.basic, Facing.BACK)

    @Test fun `flagship zoom stays on one camera from end to end`() {
        assertEquals(0.5f, flagship.range.start, 0.001f); assertEquals(30f, flagship.range.endInclusive, 0.001f)
        assertEquals(listOf(0.5f, 1f, 2f, 5f), flagship.stops)
        listOf(0.5f, 0.9f, 1f, 3f, 5f, 12f).forEach { assertEquals(ZoomRoute("0", it), flagship.route(it, "0")) }
    }

    @Test fun `separate lenses switch camera at their own magnification`() {
        assertEquals(ZoomRoute("2", 1f), separate.route(0.5f, "0"))
        assertEquals(ZoomRoute("0", 1f), separate.route(1f, "0"))
        val tele = separate.route(6f, "0")!!
        assertEquals("3", tele.cameraId); assertEquals(2f, tele.cameraZoom, 0.001f)
    }

    @Test fun `just below a switch point the open telephoto is kept`() {
        assertEquals("3", separate.route(2.9f, "3")!!.cameraId)
        assertEquals("0", separate.route(2.9f, "0")!!.cameraId)
        assertEquals("0", separate.route(2.8f, "3")!!.cameraId)
    }

    @Test fun `zoom outside the range is clamped`() {
        assertEquals(30f, flagship.route(500f, "0")!!.cameraZoom, 0.001f)
        assertEquals(1f, basic.route(0.1f, "0")!!.cameraZoom, 0.001f)
    }

    @Test fun `zoom kind is honest about digital zoom`() {
        assertEquals(ZoomKind.OPTICAL, flagship.read(1f, "2").kind)
        assertEquals(ZoomKind.SENSOR_CROP, flagship.read(2f, "2").kind)
        assertEquals(ZoomKind.DIGITAL, flagship.read(3f, "2").kind)
        assertEquals(ZoomKind.OPTICAL, flagship.read(5f, "4").kind)
        assertEquals(ZoomKind.DIGITAL, basic.read(2f, null).kind)
    }

    @Test fun `telephoto level served by the main lens is reported as digital`() {
        val r = flagship.read(5f, "2")
        assertEquals(ZoomKind.DIGITAL, r.kind); assertEquals(5f, r.crop, 0.001f)
    }

    @Test fun `a phone with no camera does not crash the planner`() {
        val p = ZoomPlanner(DeviceProfile("T", "T", "10", 29, emptyList()), Facing.BACK)
        assertNull(p.route(1f, null)); assertEquals(listOf<Float>(), p.stops)
    }

    @Test fun `plan pairs largest photo with a same-shaped preview`() {
        val c = Phones.flagship.camera("0")!!
        assertEquals(StreamPlan(SizePx(1440, 1080), SizePx(4000, 3000), PhotoFormat.JPEG, null), StreamPlanner.plan(c, AspectRatio.FOUR_THREE, PhotoFormat.JPEG))
        assertEquals(SizePx(1920, 1080), StreamPlanner.plan(c, AspectRatio.SIXTEEN_NINE, PhotoFormat.JPEG)!!.previewSize)
        assertEquals(SizePx(3000, 3000), StreamPlanner.plan(c, AspectRatio.SQUARE, PhotoFormat.JPEG)!!.stillSize)
    }

    @Test fun `RAW falls back to JPEG when the camera has none`() {
        val yes = StreamPlanner.plan(Phones.flagship.camera("0")!!, AspectRatio.FOUR_THREE, PhotoFormat.RAW_JPEG)!!
        assertEquals(SizePx(4000, 3000), yes.rawSize)
        val no = StreamPlanner.plan(Phones.basic.camera("0")!!, AspectRatio.FOUR_THREE, PhotoFormat.RAW_JPEG)!!
        assertNull(no.rawSize); assertEquals(PhotoFormat.JPEG, no.format)
    }

    @Test fun `only native shapes are offered`() {
        val c = Phones.camera("0", 6f).copy(jpegSizes = listOf(SizePx(4000, 3000), SizePx(640, 640)))
        assertEquals(listOf(AspectRatio.FOUR_THREE), StreamPlanner.aspects(c))
        assertNull(StreamPlanner.plan(c.copy(jpegSizes = emptyList()), AspectRatio.FOUR_THREE, PhotoFormat.JPEG))
    }
}
