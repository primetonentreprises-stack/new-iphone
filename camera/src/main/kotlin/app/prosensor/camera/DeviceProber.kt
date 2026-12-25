package app.prosensor.camera

import android.annotation.TargetApi
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import android.util.Size
import app.prosensor.core.capability.CameraCapability
import app.prosensor.core.capability.CameraExtension
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.DeviceProfile
import app.prosensor.core.capability.EncoderFact
import app.prosensor.core.capability.Facing
import app.prosensor.core.capability.FloatSpan
import app.prosensor.core.capability.FocusDistanceQuality
import app.prosensor.core.capability.HardwareLevel
import app.prosensor.core.capability.HighSpeedFact
import app.prosensor.core.capability.IntSpan
import app.prosensor.core.capability.LongSpan
import app.prosensor.core.capability.SizeMm
import app.prosensor.core.capability.SizePx
import app.prosensor.core.capability.VideoModeResolver
import app.prosensor.core.capability.VideoSizeFact
import app.prosensor.core.manual.ColorCalibration

/**
 * Reads what this phone's cameras and video encoders report.
 *
 * It copies facts and makes no decisions; those live in the core module, where they are tested.
 * Call it after the camera permission is granted, because Android hides some values until then.
 */
class DeviceProber(context: Context) {
    private val manager = context.getSystemService(CameraManager::class.java)

    fun probe(): DeviceProfile {
        val cameras = LinkedHashMap<String, CameraProfile>()
        val unreadable = LinkedHashMap<String, String>()
        val openable = try { manager.cameraIdList.toList() } catch (e: Exception) {
            unreadable["list"] = e.message ?: e.javaClass.simpleName
            emptyList()
        }

        fun read(id: String, canOpen: Boolean) {
            if (id in cameras || id in unreadable) return
            // One badly described camera must not hide the good ones.
            try { cameras[id] = profile(id, canOpen, manager.getCameraCharacteristics(id)) }
            catch (e: Exception) {
                Log.w(TAG, "Could not read camera $id", e)
                unreadable[id] = e.message ?: e.javaClass.simpleName
            }
        }
        openable.forEach { read(it, true) }
        cameras.values.flatMap { it.physicalIds }.forEach { read(it, false) }

        return DeviceProfile(
            manufacturer = Build.MANUFACTURER, model = Build.MODEL,
            androidRelease = Build.VERSION.RELEASE, sdk = Build.VERSION.SDK_INT,
            cameras = cameras.values.toList(), encoders = encoders(), unreadable = unreadable,
        )
    }

    private fun profile(id: String, canOpen: Boolean, c: CameraCharacteristics): CameraProfile {
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val active = checkNotNull(c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)) { "no sensor area reported" }
        val activeSize = SizePx(active.width(), active.height())
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        val eisModes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
        val oisModes = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()

        return CameraProfile(
            id = id,
            openable = canOpen,
            physicalIds = c.physicalCameraIds.toSet(),
            facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_FRONT -> Facing.FRONT
                CameraMetadata.LENS_FACING_BACK -> Facing.BACK
                else -> Facing.EXTERNAL
            },
            hardwareLevel = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> HardwareLevel.LEGACY
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> HardwareLevel.EXTERNAL
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> HardwareLevel.LIMITED
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> HardwareLevel.FULL
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> HardwareLevel.LEVEL_3
                else -> HardwareLevel.UNKNOWN
            },
            capabilities = caps.toList().mapNotNull(::capability).toSet(),
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,

            activeArray = activeSize,
            pixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.px() ?: activeSize,
            maxResolutionPixelArray =
                if (Build.VERSION.SDK_INT >= 31) c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)?.px() else null,
            sensorSizeMm = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { SizeMm(it.width, it.height) },
            focalLengthsMm = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty(),
            apertures = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty(),

            minFocusDistanceDiopters = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
            focusDistanceQuality = when (c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)) {
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> FocusDistanceQuality.UNCALIBRATED
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> FocusDistanceQuality.APPROXIMATE
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> FocusDistanceQuality.CALIBRATED
                else -> FocusDistanceQuality.UNKNOWN
            },
            hasAutoFocus = CameraMetadata.CONTROL_AF_MODE_AUTO in afModes,
            hasContinuousPictureFocus = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes,
            maxAfRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0,
            maxAeRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0,

            isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { IntSpan(it.lower, it.upper) },
            exposureTimeRangeNs = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { LongSpan(it.lower, it.upper) },
            evIndexRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { IntSpan(it.lower, it.upper) } ?: IntSpan(0, 0),
            evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f,
            whiteBalancePresets = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                ?.count { it != CameraMetadata.CONTROL_AWB_MODE_OFF && it != CameraMetadata.CONTROL_AWB_MODE_AUTO } ?: 0,
            whiteBalanceModes = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty(),
            canLockExposure = c.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true,
            canLockWhiteBalance = c.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true,
            colorCalibration = colorCalibration(c),
            fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { IntSpan(it.lower, it.upper) }.orEmpty(),

            hasOis = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in oisModes,
            hasEis = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in eisModes,
            hasPreviewStabilization = Build.VERSION.SDK_INT >= 33 &&
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in eisModes,
            hasFlash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            flashStrengthLevels = if (Build.VERSION.SDK_INT >= 33) c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1 else 1,

            zoomRatioRange = if (Build.VERSION.SDK_INT >= 30) {
                c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { FloatSpan(it.lower, it.upper) }
            } else null,
            maxDigitalZoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
            hasInSensorCrop = Build.VERSION.SDK_INT >= 34 &&
                c.get(CameraCharacteristics.SCALER_AVAILABLE_STREAM_USE_CASES)
                    ?.contains(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_CROPPED_RAW.toLong()) == true,

            previewSizes = map?.getOutputSizes(SurfaceTexture::class.java).px(),
            jpegSizes = map.sizes(ImageFormat.JPEG),
            heicSizes = map.sizes(ImageFormat.HEIC),
            ultraHdrSizes = if (Build.VERSION.SDK_INT >= 34) map.sizes(ImageFormat.JPEG_R) else emptyList(),
            rawSizes = map.sizes(ImageFormat.RAW_SENSOR),
            maxResolutionJpegSizes = if (Build.VERSION.SDK_INT >= 31) {
                c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION).sizes(ImageFormat.JPEG)
            } else emptyList(),
            videoSizes = map?.getOutputSizes(MediaRecorder::class.java)?.map {
                VideoSizeFact(SizePx(it.width, it.height), map.getOutputMinFrameDuration(MediaRecorder::class.java, it))
            }.orEmpty(),
            highSpeed = if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in caps) highSpeed(map) else emptyList(),
            tenBitFormats = if (Build.VERSION.SDK_INT >= 33) tenBit(c) else emptyList(),
            extensions = if (Build.VERSION.SDK_INT >= 31 && canOpen) extensions(id) else emptySet(),
        )
    }

    private fun capability(value: Int): CameraCapability? = when (value) {
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> CameraCapability.BACKWARD_COMPATIBLE
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> CameraCapability.MANUAL_SENSOR
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> CameraCapability.MANUAL_POST_PROCESSING
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW -> CameraCapability.RAW
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> CameraCapability.BURST_CAPTURE
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT -> CameraCapability.DEPTH_OUTPUT
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO -> CameraCapability.HIGH_SPEED_VIDEO
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> CameraCapability.LOGICAL_MULTI_CAMERA
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME -> CameraCapability.MONOCHROME
        // Compile-time constants, so they are safe to compare on older Android versions.
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR -> CameraCapability.ULTRA_HIGH_RESOLUTION
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT -> CameraCapability.TEN_BIT
        else -> null
    }

    private fun colorCalibration(c: CameraCharacteristics): ColorCalibration? {
        fun numbers(t: ColorSpaceTransform) = List(9) { t.getElement(it % 3, it / 3).toFloat() }
        val m1 = c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)?.let(::numbers) ?: return null
        val k1 = kelvinOf(c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: return null)
        val m2 = c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.let(::numbers) ?: m1
        val k2 = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.let { kelvinOf(it.toInt()) } ?: k1
        // Some phones fill these fields with zeros.
        return if ((m1 + m2).all { it.isFinite() } && m1.any { it != 0f } && m2.any { it != 0f }) ColorCalibration(k1, m1, k2, m2) else null
    }

    private fun kelvinOf(illuminant: Int): Float = when (illuminant) {
        CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_TUNGSTEN, CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_A -> 2856f
        CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_FLUORESCENT, CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_COOL_WHITE_FLUORESCENT -> 4230f
        CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D50 -> 5003f
        CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D55, CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT -> 5503f
        CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D75 -> 7504f
        else -> 6504f
    }

    private fun highSpeed(map: StreamConfigurationMap?): List<HighSpeedFact> =
        map?.highSpeedVideoSizes?.flatMap { size ->
            map.getHighSpeedVideoFpsRangesFor(size).map { HighSpeedFact(SizePx(size.width, size.height), it.upper) }
        }?.distinct().orEmpty()

    @TargetApi(33)
    private fun tenBit(c: CameraCharacteristics): List<String> {
        val profiles = c.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles ?: return emptyList()
        val dolby = setOf(
            DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF, DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF_PO,
            DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM, DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM_PO,
        )
        return buildList {
            if (DynamicRangeProfiles.HLG10 in profiles) add("HLG")
            if (DynamicRangeProfiles.HDR10 in profiles) add("HDR10")
            if (DynamicRangeProfiles.HDR10_PLUS in profiles) add("HDR10+")
            if (profiles.any { it in dolby }) add("Dolby Vision")
        }
    }

    @TargetApi(31)
    private fun extensions(id: String): Set<CameraExtension> = try {
        manager.getCameraExtensionCharacteristics(id).supportedExtensions.mapNotNull {
            when (it) {
                CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> CameraExtension.AUTO
                CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> CameraExtension.FACE_RETOUCH
                CameraExtensionCharacteristics.EXTENSION_BOKEH -> CameraExtension.BOKEH
                CameraExtensionCharacteristics.EXTENSION_HDR -> CameraExtension.HDR
                CameraExtensionCharacteristics.EXTENSION_NIGHT -> CameraExtension.NIGHT
                else -> null
            }
        }.toSet()
    } catch (e: Exception) {
        // The vendor's extension service can be missing or broken. That is not a camera failure.
        Log.w(TAG, "No extension information for camera $id", e)
        emptySet()
    }

    /** Only hardware encoders count: software ones cannot keep up with a camera at these sizes. */
    private fun encoders(): List<EncoderFact> = try {
        val types = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.isHardwareAccelerated }
            .flatMap { codec -> types.filter { it in codec.supportedTypes }.flatMap { encoderFacts(codec, it) } }
            .groupBy { it.mime to it.size }.map { (_, same) -> same.maxBy { it.maxFps } }
    } catch (e: Exception) {
        Log.w(TAG, "Could not read video encoders", e)
        emptyList()
    }

    private fun encoderFacts(codec: MediaCodecInfo, mime: String): List<EncoderFact> {
        val video = codec.getCapabilitiesForType(mime).videoCapabilities ?: return emptyList()
        return VideoModeResolver.STANDARD_SIZES.filter { video.isSizeSupported(it.width, it.height) }
            .map { EncoderFact(mime, it, video.getSupportedFrameRatesFor(it.width, it.height).upper.toInt()) }
    }

    private fun StreamConfigurationMap?.sizes(format: Int): List<SizePx> = this?.getOutputSizes(format).px()
    private fun Array<Size>?.px() = this?.map { it.px() }?.sortedByDescending { it.area }.orEmpty()
    private fun Size.px() = SizePx(width, height)

    private companion object { const val TAG = "DeviceProber" }
}
