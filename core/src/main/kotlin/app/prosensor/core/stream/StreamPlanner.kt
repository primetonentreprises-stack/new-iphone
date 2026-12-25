package app.prosensor.core.stream

import app.prosensor.core.capability.CameraCapability
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.SizePx
import kotlin.math.abs

enum class AspectRatio(val value: Float, val label: String) {
    FOUR_THREE(4f / 3f, "4:3"), SIXTEEN_NINE(16f / 9f, "16:9"), SQUARE(1f, "1:1")
}

enum class PhotoFormat { JPEG, HEIF, RAW_JPEG, RAW }

data class StreamPlan(
    val previewSize: SizePx,
    val stillSize: SizePx,
    /** What will really be saved. Differs from the request when the camera cannot deliver it. */
    val format: PhotoFormat,
    val rawSize: SizePx?,
)

/** Picks stream sizes that Android guarantees can run together. */
object StreamPlanner {
    private const val TOLERANCE = 0.03f
    private const val MIN_STILL_PIXELS = 2_000_000L

    /** Shapes the camera produces itself. The app never crops a photo behind the user's back. */
    fun aspects(c: CameraProfile): List<AspectRatio> =
        AspectRatio.entries.filter { a -> c.jpegSizes.any { matches(it, a) && it.area >= MIN_STILL_PIXELS } }
            .ifEmpty { listOf(AspectRatio.FOUR_THREE) }

    fun formats(c: CameraProfile): Set<PhotoFormat> = buildSet {
        add(PhotoFormat.JPEG)
        if (c.heicSizes.isNotEmpty()) add(PhotoFormat.HEIF)
        if (c.has(CameraCapability.RAW) && c.rawSizes.isNotEmpty()) { add(PhotoFormat.RAW_JPEG); add(PhotoFormat.RAW) }
    }

    fun plan(c: CameraProfile, aspect: AspectRatio, wanted: PhotoFormat): StreamPlan? {
        val format = if (wanted in formats(c)) wanted else PhotoFormat.JPEG
        val stills = if (format == PhotoFormat.HEIF) c.heicSizes else c.jpegSizes
        val still = stills.filter { matches(it, aspect) }.maxByOrNull { it.area }
            ?: stills.maxByOrNull { it.area } ?: return null
        val preview = previewFor(c, still) ?: return null
        val raw = if (format == PhotoFormat.RAW_JPEG || format == PhotoFormat.RAW) c.rawSizes.maxByOrNull { it.area } else null
        return StreamPlan(preview, still, format, raw)
    }

    /** The preview has the photo's shape, and stays within the 1080p size every camera guarantees. */
    private fun previewFor(c: CameraProfile, still: SizePx): SizePx? {
        val allowed = c.previewSizes.filter { it.longSide <= 1920 && it.shortSide <= 1080 }.ifEmpty { c.previewSizes }
        return allowed.filter { abs(it.aspect - still.aspect) < TOLERANCE }.maxByOrNull { it.area }
            ?: allowed.minWithOrNull(compareBy({ abs(it.aspect - still.aspect) }, { -it.area }))
    }

    private fun matches(s: SizePx, a: AspectRatio) = abs(s.aspect - a.value) < TOLERANCE
}
