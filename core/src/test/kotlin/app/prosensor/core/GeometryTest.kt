package app.prosensor.core

import app.prosensor.core.capability.Facing
import app.prosensor.core.capability.SizePx
import app.prosensor.core.geometry.Geometry
import app.prosensor.core.geometry.RectPx
import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
    private val full = RectPx(0, 0, 4000, 3000)
    private fun RectPx.center() = (left + right) / 2 to (top + bottom) / 2
    private fun tap(u: Float, v: Float, rot: Int = 90, mirror: Boolean = false, visible: RectPx = full, aspect: Float = 4f / 3) =
        Geometry.tapToSensor(u, v, rot, mirror, visible, aspect, 0.1f)

    @Test fun `rotations follow the Android definition`() {
        assertEquals(90, Geometry.previewRotation(90, 0, Facing.BACK))
        assertEquals(0, Geometry.previewRotation(90, 90, Facing.BACK))
        assertEquals(270, Geometry.previewRotation(270, 0, Facing.FRONT))
        assertEquals(180, Geometry.photoRotation(90, 90, Facing.BACK))
        assertEquals(180, Geometry.photoRotation(270, 90, Facing.FRONT))
        assertEquals(0, Geometry.photoRotation(90, 270, Facing.BACK))
    }

    @Test fun `center tap stays in the center`() {
        listOf(0, 90, 180, 270).forEach { r -> listOf(true, false).forEach { m -> assertEquals(2000 to 1500, tap(.5f, .5f, r, m).center()) } }
    }

    @Test fun `rear portrait tap at top right lands at sensor top left`() {
        // A sensor image turned 90 degrees clockwise puts its top-left corner at the top right.
        val (x, y) = tap(0.9f, 0.1f).center()
        assertEquals(400, x); assertEquals(300, y)
    }

    @Test fun `front preview is unmirrored before mapping`() {
        assertEquals(tap(0.8f, 0.3f, 270, mirror = false).center(), tap(0.2f, 0.3f, 270, mirror = true).center())
    }

    @Test fun `wide preview maps into the middle band of the sensor`() {
        val r = tap(0f, 0.5f, 0, aspect = 16f / 9).center()
        val top = tap(0.5f, 0f, 0, aspect = 16f / 9)
        assertEquals(1500, r.second)
        assertTrue("16:9 hides the top 375 rows, got $top", (top.top + top.bottom) / 2 in 370..380)
    }

    @Test fun `areas never leave the visible part of the sensor`() {
        val zoomed = Geometry.zoomCrop(SizePx(4000, 3000), 4f)
        assertEquals(RectPx(1500, 1125, 2500, 1875), zoomed)
        listOf(0f, 1f, -0.3f, 1.4f).forEach { u -> listOf(0f, 1f).forEach { v ->
            val r = tap(u, v, visible = zoomed)
            assertTrue(r.left >= zoomed.left && r.top >= zoomed.top && r.right <= zoomed.right && r.bottom <= zoomed.bottom)
            assertTrue(r.width > 0 && r.height > 0)
        } }
    }

    @Test fun `device rotation does not flicker around the diagonal`() {
        assertEquals(0, Geometry.snapDeviceRotation(50, 0)); assertEquals(90, Geometry.snapDeviceRotation(50, 90))
        assertEquals(90, Geometry.snapDeviceRotation(80, 0)); assertEquals(270, Geometry.snapDeviceRotation(290, 0))
        assertEquals(0, Geometry.snapDeviceRotation(355, 0)); assertEquals(180, Geometry.snapDeviceRotation(-1, 180))
        assertEquals(0, Geometry.snapDeviceRotation(350, 270))
    }

    @Test fun `horizon tilt works in every orientation and hides when flat`() {
        assertEquals(0f, Geometry.horizonTilt(0f, 9.8f, 0f)!!, 0.01f)
        assertEquals(0f, Geometry.horizonTilt(9.8f, 0f, 0f)!!, 0.01f)
        assertEquals(5.7f, Geometry.horizonTilt(0.98f, 9.8f, 0f)!!, 0.1f)
        assertNull(Geometry.horizonTilt(0.2f, 0.3f, 9.8f))
    }
}
