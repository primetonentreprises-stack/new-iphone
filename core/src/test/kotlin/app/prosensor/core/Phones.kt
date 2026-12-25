package app.prosensor.core

import app.prosensor.core.capability.*
import app.prosensor.core.capability.CameraCapability.*

/** Invented phones covering the main kinds of camera hardware. They do not describe real models. */
object Phones {
    private val jpeg = listOf(SizePx(4000, 3000), SizePx(4000, 2252), SizePx(3000, 3000), SizePx(1920, 1080), SizePx(640, 480))
    private val preview = listOf(SizePx(1920, 1440), SizePx(1920, 1080), SizePx(1440, 1080), SizePx(1080, 1080), SizePx(1280, 720), SizePx(640, 480))

    fun camera(
        id: String, focal: Float, facing: Facing = Facing.BACK, openable: Boolean = true,
        physical: Set<String> = emptySet(), zoom: FloatSpan? = FloatSpan(1f, 8f), caps: Set<CameraCapability> = setOf(BACKWARD_COMPATIBLE),
    ) = CameraProfile(
        id = id, openable = openable, physicalIds = physical, facing = facing, hardwareLevel = HardwareLevel.FULL,
        capabilities = caps, activeArray = SizePx(4000, 3000), pixelArray = SizePx(4000, 3000),
        sensorSizeMm = SizeMm(8f, 6f), focalLengthsMm = listOf(focal), hasAutoFocus = true, hasContinuousPictureFocus = true,
        maxAfRegions = 1, maxAeRegions = 1, evIndexRange = IntSpan(-12, 12), evStep = 1f / 6, zoomRatioRange = zoom, maxDigitalZoom = 8f,
        previewSizes = preview, jpegSizes = jpeg, fpsRanges = listOf(IntSpan(15, 30), IntSpan(30, 30)), whiteBalancePresets = 8, hasFlash = true,
    )

    /** One logical camera containing three lenses, as on many flagships. */
    val flagship = DeviceProfile("Test", "Flagship", "16", 36, listOf(
        camera("0", 6f, physical = setOf("2", "3", "4"), zoom = FloatSpan(0.5f, 30f),
            caps = setOf(BACKWARD_COMPATIBLE, LOGICAL_MULTI_CAMERA, RAW, MANUAL_SENSOR, MANUAL_POST_PROCESSING)).copy(
            rawSizes = listOf(SizePx(4000, 3000)), heicSizes = listOf(SizePx(4000, 3000)),
            isoRange = IntSpan(50, 6400), exposureTimeRangeNs = LongSpan(100_000, 16_000_000_000),
            videoSizes = listOf(VideoSizeFact(SizePx(3840, 2160), 16_666_666), VideoSizeFact(SizePx(1920, 1080), 16_666_666)),
            fpsRanges = listOf(IntSpan(15, 30), IntSpan(30, 30), IntSpan(60, 60)),
            highSpeed = listOf(HighSpeedFact(SizePx(1920, 1080), 240)), extensions = setOf(CameraExtension.NIGHT)),
        camera("1", 3f, Facing.FRONT).copy(sensorOrientation = 270, hasFlash = false),
        camera("2", 6f, openable = false).copy(hasInSensorCrop = true),
        camera("3", 3f, openable = false).copy(minFocusDistanceDiopters = 33f, focusDistanceQuality = FocusDistanceQuality.CALIBRATED),
        camera("4", 30f, openable = false),
    ), encoders = listOf(
        EncoderFact("video/hevc", SizePx(3840, 2160), 60), EncoderFact("video/avc", SizePx(3840, 2160), 30),
        EncoderFact("video/hevc", SizePx(1920, 1080), 240),
    ))

    /** Lenses exposed as separate cameras, with no shared zoom. */
    val separateLenses = DeviceProfile("Test", "Separate", "14", 34, listOf(
        camera("0", 6f), camera("1", 3f, Facing.FRONT), camera("2", 3f), camera("3", 18f),
    ))

    /** A basic phone: one usable rear camera, a depth helper sensor and few controls. */
    val basic = DeviceProfile("Test", "Basic", "10", 29, listOf(
        camera("0", 6f, zoom = null).copy(hardwareLevel = HardwareLevel.LIMITED, whiteBalancePresets = 5),
        camera("1", 3f, Facing.FRONT, zoom = null).copy(hasAutoFocus = false, maxAfRegions = 0, hasFlash = false),
        camera("2", 2f, caps = setOf(DEPTH_OUTPUT)).copy(jpegSizes = emptyList()),
    ))
}
