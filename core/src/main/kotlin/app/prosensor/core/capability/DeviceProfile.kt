package app.prosensor.core.capability

import app.prosensor.core.manual.ColorCalibration
import kotlin.math.hypot

/*
 * The facts a phone reports about its cameras, copied out of Android's CameraCharacteristics
 * into plain Kotlin. Nothing here is guessed: a value the phone does not report is null or empty.
 * Keeping it free of Android types is what lets every decision made from it be unit-tested.
 */

data class SizePx(val width: Int, val height: Int) {
    val area: Long get() = width.toLong() * height
    val longSide: Int get() = maxOf(width, height)
    val shortSide: Int get() = minOf(width, height)
    val aspect: Float get() = if (shortSide == 0) 0f else longSide.toFloat() / shortSide
    val megapixels: Float get() = area / 1_000_000f
    override fun toString() = "${width}x$height"
}

data class SizeMm(val width: Float, val height: Float)
data class IntSpan(val min: Int, val max: Int)
data class LongSpan(val min: Long, val max: Long)
data class FloatSpan(val min: Float, val max: Float) {
    operator fun contains(v: Float) = v >= min - 0.001f && v <= max + 0.001f
}

enum class Facing { BACK, FRONT, EXTERNAL }

/** Declared from least to most capable, so levels can be compared. */
enum class HardwareLevel { UNKNOWN, LEGACY, EXTERNAL, LIMITED, FULL, LEVEL_3 }

enum class CameraCapability {
    BACKWARD_COMPATIBLE, MANUAL_SENSOR, MANUAL_POST_PROCESSING, RAW, BURST_CAPTURE,
    DEPTH_OUTPUT, LOGICAL_MULTI_CAMERA, MONOCHROME, ULTRA_HIGH_RESOLUTION, TEN_BIT, HIGH_SPEED_VIDEO,
}

/** Vendor-made processing modes that a phone may offer to third-party apps. */
enum class CameraExtension { AUTO, FACE_RETOUCH, BOKEH, HDR, NIGHT }

enum class FocusDistanceQuality { UNKNOWN, UNCALIBRATED, APPROXIMATE, CALIBRATED }

/** A video size, and the shortest time per frame the camera can sustain at that size. */
data class VideoSizeFact(val size: SizePx, val minFrameDurationNs: Long)
data class HighSpeedFact(val size: SizePx, val fps: Int)
/** The highest frame rate a hardware encoder accepts at [size]. */
data class EncoderFact(val mime: String, val size: SizePx, val maxFps: Int)

data class CameraProfile(
    val id: String,
    /** False for a lens that can only be reached through the logical camera that contains it. */
    val openable: Boolean,
    val physicalIds: Set<String> = emptySet(),
    val facing: Facing,
    val hardwareLevel: HardwareLevel = HardwareLevel.UNKNOWN,
    val capabilities: Set<CameraCapability> = emptySet(),
    val sensorOrientation: Int = 90,

    val activeArray: SizePx,
    val pixelArray: SizePx,
    val maxResolutionPixelArray: SizePx? = null,
    val sensorSizeMm: SizeMm? = null,
    val focalLengthsMm: List<Float> = emptyList(),
    val apertures: List<Float> = emptyList(),

    val minFocusDistanceDiopters: Float? = null,
    val focusDistanceQuality: FocusDistanceQuality = FocusDistanceQuality.UNKNOWN,
    val hasAutoFocus: Boolean = false,
    val hasContinuousPictureFocus: Boolean = false,
    val maxAfRegions: Int = 0,
    val maxAeRegions: Int = 0,

    val isoRange: IntSpan? = null,
    val exposureTimeRangeNs: LongSpan? = null,
    val evIndexRange: IntSpan = IntSpan(0, 0),
    val evStep: Float = 0f,
    val whiteBalancePresets: Int = 0,
    /** Android's numbers for the presets above. */
    val whiteBalanceModes: List<Int> = emptyList(),
    val canLockExposure: Boolean = false,
    val canLockWhiteBalance: Boolean = false,
    val colorCalibration: ColorCalibration? = null,
    val fpsRanges: List<IntSpan> = emptyList(),

    val hasOis: Boolean = false,
    val hasEis: Boolean = false,
    val hasPreviewStabilization: Boolean = false,
    val hasFlash: Boolean = false,
    /** Brightness steps of the steady light (torch). The flash burst itself is not adjustable here. */
    val flashStrengthLevels: Int = 1,

    val zoomRatioRange: FloatSpan? = null,
    val maxDigitalZoom: Float = 1f,
    /** The phone declares a RAW stream cropped on the sensor: evidence of true in-sensor zoom. */
    val hasInSensorCrop: Boolean = false,

    val previewSizes: List<SizePx> = emptyList(),
    val jpegSizes: List<SizePx> = emptyList(),
    val heicSizes: List<SizePx> = emptyList(),
    val ultraHdrSizes: List<SizePx> = emptyList(),
    val rawSizes: List<SizePx> = emptyList(),
    val maxResolutionJpegSizes: List<SizePx> = emptyList(),
    val videoSizes: List<VideoSizeFact> = emptyList(),
    val highSpeed: List<HighSpeedFact> = emptyList(),
    val tenBitFormats: List<String> = emptyList(),
    val extensions: Set<CameraExtension> = emptySet(),
) {
    fun has(c: CameraCapability) = c in capabilities

    val hasManualExposure get() = has(CameraCapability.MANUAL_SENSOR) && isoRange != null && exposureTimeRangeNs != null
    val hasManualFocus get() = has(CameraCapability.MANUAL_SENSOR) && (minFocusDistanceDiopters ?: 0f) > 0f
    val hasManualWhiteBalance get() = has(CameraCapability.MANUAL_POST_PROCESSING)

    /** Depth-only and other helper sensors cannot take a normal photo. */
    val takesPhotos: Boolean
        get() = jpegSizes.isNotEmpty() && (has(CameraCapability.BACKWARD_COMPATIBLE) || capabilities.isEmpty())

    /**
     * Focal length on a 35mm-film camera with the same diagonal field of view.
     * The reported sensor size covers the whole pixel array, so it is scaled to the active part.
     */
    val equivalentFocalLengthMm: Float?
        get() {
            val focal = focalLengthsMm.firstOrNull()?.takeIf { it > 0f } ?: return null
            val mm = sensorSizeMm ?: return null
            if (pixelArray.width <= 0 || pixelArray.height <= 0) return null
            val w = mm.width * activeArray.width / pixelArray.width
            val h = mm.height * activeArray.height / pixelArray.height
            val diagonal = hypot(w, h)
            return if (diagonal > 0f) focal * FULL_FRAME_DIAGONAL_MM / diagonal else null
        }

    private companion object { const val FULL_FRAME_DIAGONAL_MM = 43.27f }
}

data class DeviceProfile(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdk: Int,
    val cameras: List<CameraProfile>,
    val encoders: List<EncoderFact> = emptyList(),
    /** Cameras Android listed but whose details could not be read, with the reason. */
    val unreadable: Map<String, String> = emptyMap(),
) {
    /** Many phones repeat the brand in the model name, such as "INFINIX" and "Infinix X6728B". */
    val displayName: String get() = if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"

    fun camera(id: String) = cameras.firstOrNull { it.id == id }
    /** Android lists the main camera of each facing first. */
    fun primary(facing: Facing) = cameras.firstOrNull { it.openable && it.facing == facing && it.takesPhotos }
}
