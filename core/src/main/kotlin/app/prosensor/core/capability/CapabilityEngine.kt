package app.prosensor.core.capability

import java.util.Locale
import kotlin.math.roundToInt

enum class FeatureGroup(val title: String) {
    LENSES("Lenses"), PHOTO("Photo"), MANUAL("Manual control"), VIDEO("Video"), PROCESSING("Phone maker's processing"),
}

/** [inApp] is false for things the phone can do that this version of the app does not use yet. */
enum class Feature(val group: FeatureGroup, val title: String, val inApp: Boolean) {
    ULTRAWIDE(FeatureGroup.LENSES, "Ultrawide lens", true),
    TELEPHOTO(FeatureGroup.LENSES, "Telephoto lens", true),
    SEAMLESS_ZOOM(FeatureGroup.LENSES, "Seamless lens switching", true),
    CLOSE_FOCUS(FeatureGroup.LENSES, "Close-up focus", true),
    OIS(FeatureGroup.LENSES, "Optical stabilization", true),

    HIGH_RESOLUTION(FeatureGroup.PHOTO, "Full-resolution photos", false),
    RAW(FeatureGroup.PHOTO, "RAW (DNG) photos", true),
    HEIF(FeatureGroup.PHOTO, "HEIF photos", true),
    ULTRA_HDR(FeatureGroup.PHOTO, "Ultra HDR photos", false),
    FLASH(FeatureGroup.PHOTO, "Flash", true),
    TAP_FOCUS(FeatureGroup.PHOTO, "Tap to focus", true),
    EXPOSURE_COMPENSATION(FeatureGroup.PHOTO, "Exposure compensation", true),

    MANUAL_EXPOSURE(FeatureGroup.MANUAL, "Manual ISO and shutter speed", true),
    MANUAL_FOCUS(FeatureGroup.MANUAL, "Manual focus", true),
    MANUAL_WHITE_BALANCE(FeatureGroup.MANUAL, "Manual white balance", true),

    VIDEO_4K(FeatureGroup.VIDEO, "4K video", false),
    VIDEO_8K(FeatureGroup.VIDEO, "8K video", false),
    HIGH_FRAME_RATE(FeatureGroup.VIDEO, "Slow motion (120 fps or more)", false),
    TEN_BIT_VIDEO(FeatureGroup.VIDEO, "10-bit HDR video", false),
    EIS(FeatureGroup.VIDEO, "Electronic stabilization", false),

    VENDOR_NIGHT(FeatureGroup.PROCESSING, "Night mode", false),
    VENDOR_HDR(FeatureGroup.PROCESSING, "HDR", false),
    VENDOR_BOKEH(FeatureGroup.PROCESSING, "Portrait blur", false),
}

enum class Support { SUPPORTED, ALTERNATIVE, UNSUPPORTED }

/** [detail] says what the phone offers, or why a feature is missing and what is used instead. */
data class FeatureResult(val feature: Feature, val support: Support, val detail: String)

data class CapabilityReport(
    val device: DeviceProfile,
    val rearLenses: List<Lens>,
    val frontLenses: List<Lens>,
    val features: List<FeatureResult>,
    val videoModes: List<VideoMode>,
) {
    fun result(f: Feature) = features.first { it.feature == f }
    fun supports(f: Feature) = result(f).support == Support.SUPPORTED
}

/** Turns the reported facts into a yes, a "yes, in another way", or a no with a reason. */
object CapabilityEngine {

    fun assess(device: DeviceProfile): CapabilityReport {
        val main = device.primary(Facing.BACK) ?: device.primary(Facing.FRONT)
        val rear = LensClassifier.classify(device, Facing.BACK)
        val front = LensClassifier.classify(device, Facing.FRONT)
        val video = main?.let { VideoModeResolver.resolve(it, device.encoders) }.orEmpty()
        val features = if (main == null) {
            Feature.entries.map { FeatureResult(it, Support.UNSUPPORTED, "Android reports no usable camera on this device.") }
        } else {
            Feature.entries.map { judge(it, device, main, rear, video) }
        }
        return CapabilityReport(device, rear, front, features, video)
    }

    private fun judge(f: Feature, d: DeviceProfile, main: CameraProfile, rear: List<Lens>, video: List<VideoMode>): FeatureResult {
        fun yes(detail: String) = FeatureResult(f, Support.SUPPORTED, detail)
        fun other(detail: String) = FeatureResult(f, Support.ALTERNATIVE, detail)
        fun no(detail: String) = FeatureResult(f, Support.UNSUPPORTED, detail)
        val used = usedCameras(d, main, rear)

        return when (f) {
            Feature.ULTRAWIDE -> rear.firstOrNull { it.role == LensRole.ULTRAWIDE }?.let { yes(describe(it)) }
                ?: no("No ultrawide lens is open to other camera apps. The phone's own camera may still use one.")

            Feature.TELEPHOTO -> rear.filter { it.role == LensRole.TELEPHOTO || it.role == LensRole.LONG_TELEPHOTO }
                .takeIf { it.isNotEmpty() }?.let { yes(it.joinToString { l -> describe(l) }) }
                ?: other("No telephoto lens is open to other camera apps. Zoom is digital, and marked as digital.")

            Feature.SEAMLESS_ZOOM -> when {
                rear.size < 2 -> no("Only one rear lens is available.")
                rear.all { it.openId == main.id } -> yes("The phone matches color and exposure between lenses as you zoom.")
                else -> other("At least one lens opens as a separate camera, so the preview pauses briefly when switching.")
            }

            Feature.CLOSE_FOCUS -> {
                val best = used.filter { it.focusDistanceQuality == FocusDistanceQuality.APPROXIMATE || it.focusDistanceQuality == FocusDistanceQuality.CALIBRATED }
                    .mapNotNull { it.minFocusDistanceDiopters }.filter { it > 0f }.maxOrNull()
                when {
                    best == null -> no("The phone does not report a measured closest focus distance.")
                    best >= MACRO_DIOPTERS -> yes("Focuses as close as ${fmt(100f / best)} cm.")
                    else -> no("The closest focus is ${fmt(100f / best)} cm, too far for true close-ups.")
                }
            }

            Feature.OIS -> if (used.any { it.hasOis }) yes("On ${used.count { it.hasOis }} of ${used.size} rear cameras checked.")
                else other("No optical stabilization. The camera relies on shorter exposures.")

            Feature.HIGH_RESOLUTION -> main.maxResolutionJpegSizes.maxByOrNull { it.area }?.let { yes("Up to ${mp(it)}.") }
                ?: no("Other camera apps get at most ${main.jpegSizes.maxByOrNull { it.area }?.let(::mp) ?: "an unknown size"}, even if the sensor is advertised with more.")

            Feature.RAW -> if (main.has(CameraCapability.RAW) && main.rawSizes.isNotEmpty()) yes("${mp(main.rawSizes.maxBy { it.area })} from the main camera.")
                else no("The main camera does not give RAW data to other camera apps. JPEG is used.")

            Feature.HEIF -> if (main.heicSizes.isNotEmpty()) yes("Smaller files at similar quality.")
                else other("Not offered by this phone. JPEG is used.")

            Feature.ULTRA_HDR -> if (main.ultraHdrSizes.isNotEmpty()) yes("Up to ${mp(main.ultraHdrSizes.maxBy { it.area })}.")
                else no(if (d.sdk < 34) "Needs Android 14. This phone runs Android ${d.androidRelease}." else "Not offered by the main camera.")

            Feature.FLASH -> when {
                !main.hasFlash -> no("The main camera has no flash.")
                main.flashStrengthLevels > 1 -> yes("On, off and automatic. The steady light has ${main.flashStrengthLevels} brightness levels.")
                else -> yes("On, off and automatic.")
            }

            Feature.TAP_FOCUS -> when {
                main.hasAutoFocus && main.maxAfRegions > 0 -> yes("Tap anywhere to focus and set exposure.")
                main.maxAeRegions > 0 -> other("The lens focus cannot be aimed. Tapping sets exposure only.")
                else -> no("The main camera cannot aim focus or exposure at a point.")
            }

            Feature.EXPOSURE_COMPENSATION -> if (main.evIndexRange.max > main.evIndexRange.min && main.evStep > 0f) {
                yes("${signed(main.evIndexRange.min * main.evStep)} to ${signed(main.evIndexRange.max * main.evStep)} EV.")
            } else no("The main camera has a fixed exposure target.")

            Feature.MANUAL_EXPOSURE -> {
                val iso = main.isoRange; val time = main.exposureTimeRangeNs
                if (main.hasManualExposure && iso != null && time != null) {
                    yes("ISO ${iso.min} to ${iso.max}, ${shutter(time.min)} to ${shutter(time.max)}.")
                } else other("The phone does not allow it. Exposure compensation is used instead.")
            }

            Feature.MANUAL_FOCUS -> if (main.hasManualFocus) {
                val measured = main.focusDistanceQuality == FocusDistanceQuality.APPROXIMATE || main.focusDistanceQuality == FocusDistanceQuality.CALIBRATED
                // Without calibration the reported number is not a distance, so none is claimed.
                yes(if (measured) "From ${fmt(100f / main.minFocusDistanceDiopters!!)} cm to infinity."
                    else "The full range of the lens. The phone does not report real distances.")
            } else other("The phone does not allow it. Tap to focus is used instead.")

            Feature.MANUAL_WHITE_BALANCE -> when {
                main.hasManualWhiteBalance -> yes("Any color temperature.")
                main.whiteBalancePresets > 1 -> other("${main.whiteBalancePresets} presets, such as daylight and cloudy.")
                else -> no("Automatic only.")
            }

            Feature.VIDEO_4K -> best(video, 2160)?.let { yes(it) } ?: no("The main camera and video encoder do not support it together.")
            Feature.VIDEO_8K -> best(video, 4320)?.let { yes(it) } ?: no("The main camera and video encoder do not support it together.")
            Feature.HIGH_FRAME_RATE -> video.filter { it.highSpeed }.maxWithOrNull(compareBy({ it.fps }, { it.size.area }))
                ?.let { yes("Up to ${it.fps} fps at ${it.size.shortSide}p.") } ?: no("Not offered to other camera apps.")

            Feature.TEN_BIT_VIDEO -> if (main.tenBitFormats.isNotEmpty()) yes(main.tenBitFormats.joinToString() + ".")
                else no(if (d.sdk < 33) "Needs Android 13. This phone runs Android ${d.androidRelease}." else "Not offered by the main camera.")

            Feature.EIS -> when {
                main.hasPreviewStabilization -> yes("For both the preview and the recording.")
                main.hasEis -> yes("For recordings.")
                else -> no("Not offered by the main camera.")
            }

            Feature.VENDOR_NIGHT -> vendor(f, main, CameraExtension.NIGHT, d)
            Feature.VENDOR_HDR -> vendor(f, main, CameraExtension.HDR, d)
            Feature.VENDOR_BOKEH -> vendor(f, main, CameraExtension.BOKEH, d)
        }
    }

    /** The main camera plus the sensors behind every lens in use. */
    private fun usedCameras(d: DeviceProfile, main: CameraProfile, rear: List<Lens>) =
        rear.mapNotNull { d.camera(it.physicalId) }.ifEmpty { listOf(main) }

    private fun vendor(f: Feature, c: CameraProfile, e: CameraExtension, d: DeviceProfile) = when {
        e in c.extensions -> FeatureResult(f, Support.SUPPORTED, "The phone maker shares this with other camera apps.")
        d.sdk < 31 -> FeatureResult(f, Support.UNSUPPORTED, "Needs Android 12. This phone runs Android ${d.androidRelease}.")
        else -> FeatureResult(f, Support.UNSUPPORTED, "The phone maker keeps this for its own camera app.")
    }

    private fun best(modes: List<VideoMode>, lines: Int) =
        modes.filter { it.size.shortSide == lines && !it.highSpeed }.maxByOrNull { it.fps }?.let { "Up to ${it.fps} fps." }

    private fun describe(l: Lens) =
        zoomLabel(l.magnification) + (l.equivalentFocalLengthMm?.let { ", ${it.roundToInt()} mm equivalent" } ?: "")

    /** True close-ups need focus at about 7 cm or nearer. */
    private const val MACRO_DIOPTERS = 14f

    private fun mp(s: SizePx) = "${s.megapixels.roundToInt()} MP"
    private fun signed(v: Float) = String.format(Locale.US, "%+.1f", v)
    private fun fmt(v: Float) = if (v >= 10f) v.roundToInt().toString() else String.format(Locale.US, "%.1f", v)

    fun shutter(ns: Long): String {
        val s = ns / 1e9
        return if (s >= 0.4) (if (s >= 10) "${s.roundToInt()} s" else String.format(Locale.US, "%.1f s", s))
        else "1/${(1 / s).roundToInt()} s"
    }

    fun zoomLabel(m: Float): String {
        val tenths = (m * 10).roundToInt()
        return if (tenths % 10 == 0) "${tenths / 10}x" else "${tenths / 10}.${tenths % 10}x"
    }
}
