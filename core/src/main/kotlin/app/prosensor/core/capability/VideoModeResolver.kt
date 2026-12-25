package app.prosensor.core.capability

data class VideoMode(val size: SizePx, val fps: Int, val highSpeed: Boolean, val mimes: Set<String>)

/**
 * A size and frame rate counts as supported only when all three parts agree:
 * the camera can read frames that fast, auto-exposure (or manual timing) can hold that rate,
 * and a hardware encoder accepts that size at that rate.
 */
object VideoModeResolver {
    val STANDARD_SIZES = listOf(
        SizePx(1280, 720), SizePx(1920, 1080), SizePx(2560, 1440), SizePx(3840, 2160), SizePx(7680, 4320),
    )
    val STANDARD_FPS = listOf(24, 25, 30, 50, 60)
    private const val ROUNDING = 1.02

    fun resolve(camera: CameraProfile, encoders: List<EncoderFact>): List<VideoMode> {
        fun mimesFor(size: SizePx, fps: Int) =
            encoders.filter { it.size == size && it.maxFps >= fps }.map { it.mime }.toSet()

        val regular = camera.videoSizes.filter { it.size in STANDARD_SIZES }.flatMap { fact ->
            STANDARD_FPS.mapNotNull { fps ->
                val fastEnough = fact.minFrameDurationNs in 1..(1e9 / fps * ROUNDING).toLong()
                val mimes = mimesFor(fact.size, fps)
                if (fastEnough && canHold(camera, fps) && mimes.isNotEmpty()) {
                    VideoMode(fact.size, fps, false, mimes)
                } else null
            }
        }
        val high = camera.highSpeed.filter { it.fps >= 120 }.mapNotNull { fact ->
            mimesFor(fact.size, fact.fps).takeIf { it.isNotEmpty() }?.let { VideoMode(fact.size, fact.fps, true, it) }
        }
        return (regular + high).distinct().sortedWith(compareByDescending<VideoMode> { it.size.area }.thenByDescending { it.fps })
    }

    /** Rates such as 24 often have no auto-exposure range of their own; manual frame timing covers them. */
    private fun canHold(camera: CameraProfile, fps: Int): Boolean =
        camera.fpsRanges.any { it.max == fps } ||
            (camera.has(CameraCapability.MANUAL_SENSOR) && camera.fpsRanges.any { fps in it.min..it.max })
}
