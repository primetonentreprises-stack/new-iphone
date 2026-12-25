package app.prosensor.core.geometry

import app.prosensor.core.capability.Facing
import app.prosensor.core.capability.SizePx
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

data class RectPx(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

object Geometry {
    /** Clockwise turn that brings the sensor image upright on the screen. */
    fun previewRotation(sensorOrientation: Int, displayDegrees: Int, facing: Facing): Int =
        if (facing == Facing.FRONT) (sensorOrientation + displayDegrees) % 360
        else (sensorOrientation - displayDegrees + 360) % 360

    /** Clockwise turn to record in the photo, for a phone held at [deviceDegrees]. */
    fun photoRotation(sensorOrientation: Int, deviceDegrees: Int, facing: Facing): Int =
        if (facing == Facing.FRONT) (sensorOrientation - deviceDegrees + 360) % 360
        else (sensorOrientation + deviceDegrees) % 360

    /**
     * Snaps a raw tilt angle to the nearest quarter turn. It keeps [current] until the phone has
     * turned well past the halfway point, so the icons do not flicker at 45 degrees.
     */
    fun snapDeviceRotation(rawDegrees: Int, current: Int): Int {
        if (rawDegrees < 0) return current
        val distance = abs(rawDegrees - current).let { minOf(it, 360 - it) }
        return if (distance < 60) current else ((rawDegrees + 45) / 90 * 90) % 360
    }

    /** Centered crop used for zoom on phones without a zoom-ratio control (Android 10). */
    fun zoomCrop(active: SizePx, zoom: Float): RectPx {
        val w = (active.width / zoom.coerceAtLeast(1f)).roundToInt()
        val h = (active.height / zoom.coerceAtLeast(1f)).roundToInt()
        val l = (active.width - w) / 2
        val t = (active.height - h) / 2
        return RectPx(l, t, l + w, t + h)
    }

    /**
     * Converts a tap on the preview to an area on the sensor.
     *
     * [u] and [v] run from 0 to 1 across the visible preview. [visible] is the part of the sensor
     * the zoom exposes. The preview shows only the middle of it when their shapes differ, for
     * example a 16:9 preview from a 4:3 sensor.
     */
    fun tapToSensor(
        u: Float, v: Float, rotation: Int, mirrored: Boolean,
        visible: RectPx, streamAspect: Float, areaFraction: Float,
    ): RectPx {
        val x0 = if (mirrored) 1f - u else u
        val (sx, sy) = when (rotation) {
            90 -> v to 1f - x0
            180 -> 1f - x0 to 1f - v
            270 -> 1f - v to x0
            else -> x0 to v
        }
        val sensorAspect = visible.width.toFloat() / visible.height
        val shownW: Float; val shownH: Float
        if (sensorAspect > streamAspect) { shownH = visible.height.toFloat(); shownW = shownH * streamAspect }
        else { shownW = visible.width.toFloat(); shownH = shownW / streamAspect }
        val cx = visible.left + (visible.width - shownW) / 2 + sx.coerceIn(0f, 1f) * shownW
        val cy = visible.top + (visible.height - shownH) / 2 + sy.coerceIn(0f, 1f) * shownH
        val half = minOf(shownW, shownH) * areaFraction / 2
        return RectPx(
            (cx - half).roundToInt().coerceIn(visible.left, visible.right - 1),
            (cy - half).roundToInt().coerceIn(visible.top, visible.bottom - 1),
            (cx + half).roundToInt().coerceIn(visible.left + 1, visible.right),
            (cy + half).roundToInt().coerceIn(visible.top + 1, visible.bottom),
        )
    }

    /**
     * Degrees the horizon is off level, from gravity along the screen's x and y axes.
     * Null when the phone points nearly straight up or down, where "level" has no meaning.
     */
    fun horizonTilt(gx: Float, gy: Float, gz: Float): Float? {
        val inPlane = hypot(gx, gy)
        if (inPlane < abs(gz) * 0.5f || inPlane < 1f) return null
        val angle = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        val nearest = (angle / 90f).roundToInt() * 90f
        return angle - nearest
    }
}
