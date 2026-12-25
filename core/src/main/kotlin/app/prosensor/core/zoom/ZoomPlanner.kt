package app.prosensor.core.zoom

import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.DeviceProfile
import app.prosensor.core.capability.Facing
import app.prosensor.core.capability.Lens
import app.prosensor.core.capability.LensClassifier
import kotlin.math.abs

/** How a zoom level is produced. Only OPTICAL and SENSOR_CROP keep full detail. */
enum class ZoomKind { OPTICAL, SENSOR_CROP, DIGITAL }

/** Open camera [cameraId] and ask it for [cameraZoom]. */
data class ZoomRoute(val cameraId: String, val cameraZoom: Float)

data class ZoomReading(val kind: ZoomKind, /** Enlargement beyond the lens in use. */ val crop: Float)

/**
 * Maps the zoom number the photographer sees (1x is always the main lens) to a camera and a zoom
 * value on that camera.
 */
class ZoomPlanner(private val device: DeviceProfile, facing: Facing) {
    private val main: CameraProfile? = device.primary(facing)
    val lenses: List<Lens> = LensClassifier.classify(device, facing)

    val range: ClosedFloatingPointRange<Float> = run {
        val spans = lenses.mapNotNull { l -> spanOf(l) }
        if (spans.isEmpty()) 1f..1f
        else spans.minOf { it.start }..minOf(spans.maxOf { it.endInclusive }, lenses.maxOf { it.magnification } * MAX_CROP)
    }

    /** Quick zoom buttons: every lens, plus 2x when there is a gap to fill. */
    val stops: List<Float> = run {
        val s = lenses.map { it.magnification }.filter { it in range }.toMutableList()
        if (s.none { abs(it - 2f) < 0.4f } && 2f in range) s += 2f
        s.sorted()
    }

    /**
     * [currentCameraId] adds a little stickiness, so a finger resting at a switch point does not
     * make the app reopen cameras back and forth.
     */
    fun route(zoom: Float, currentCameraId: String?): ZoomRoute? {
        val z = zoom.coerceIn(range.start, range.endInclusive)
        val lens = lenses.lastOrNull { l ->
            val from = l.magnification * if (l.openId == currentCameraId && !l.viaLogicalZoom && l.openId != main?.id) 0.95f else 0.99f
            z >= from
        } ?: lenses.firstOrNull() ?: return null
        val span = nativeSpan(lens.openId) ?: return ZoomRoute(lens.openId, 1f)
        val base = if (lens.openId == main?.id) 1f else lens.magnification
        return ZoomRoute(lens.openId, (z / base).coerceIn(span.start, span.endInclusive))
    }

    /**
     * [activePhysicalId] is the sensor the phone says it is really using. In dim light or up close,
     * phones often zoom digitally on the main lens instead of switching to the telephoto, and this
     * is how the app avoids calling that optical.
     */
    fun read(zoom: Float, activePhysicalId: String?): ZoomReading {
        val lens = lenses.firstOrNull { it.physicalId == activePhysicalId }
            ?: lenses.lastOrNull { zoom >= it.magnification * 0.97f }
            ?: return ZoomReading(ZoomKind.DIGITAL, zoom)
        val crop = zoom / lens.magnification
        return when {
            crop < 1.04f -> ZoomReading(ZoomKind.OPTICAL, 1f)
            crop <= 2.05f && device.camera(lens.physicalId)?.hasInSensorCrop == true -> ZoomReading(ZoomKind.SENSOR_CROP, crop)
            else -> ZoomReading(ZoomKind.DIGITAL, crop)
        }
    }

    private fun spanOf(l: Lens): ClosedFloatingPointRange<Float>? {
        val native = nativeSpan(l.openId) ?: return null
        val base = if (l.openId == main?.id) 1f else l.magnification
        return native.start * base..native.endInclusive * base
    }

    private fun nativeSpan(id: String): ClosedFloatingPointRange<Float>? {
        val c = device.camera(id) ?: return null
        return c.zoomRatioRange?.let { it.min..it.max } ?: 1f..maxOf(1f, c.maxDigitalZoom)
    }

    private companion object {
        /** Digital zoom past this many times the longest lens gives no usable detail. */
        const val MAX_CROP = 10f
    }
}
