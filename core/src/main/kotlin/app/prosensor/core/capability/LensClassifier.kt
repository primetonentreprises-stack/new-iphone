package app.prosensor.core.capability

import kotlin.math.abs

enum class LensRole { MAIN, ULTRAWIDE, TELEPHOTO, LONG_TELEPHOTO, FRONT }

/**
 * One physical lens the app can use.
 * [magnification] is relative to the main lens on the same side, which is 1x.
 * [openId] is the camera to open and [physicalId] the sensor behind the lens (they differ when the
 * lens is reached through a logical camera).
 */
data class Lens(
    val role: LensRole,
    val magnification: Float,
    val openId: String,
    val physicalId: String,
    val viaLogicalZoom: Boolean,
    val equivalentFocalLengthMm: Float?,
)

/**
 * Works out which lenses a phone has from optics alone, never from the brand or model name.
 *
 * Android does not say whether a telephoto is a folded "periscope", or whether a small extra camera
 * is a macro module, so neither claim is made: lenses of 4x and more are called long telephoto.
 */
object LensClassifier {
    private const val SAME_LENS = 0.08f
    private const val LONG_TELE_FROM = 4f

    fun classify(device: DeviceProfile, facing: Facing): List<Lens> {
        val main = device.primary(facing) ?: return emptyList()
        val mainEquivalent = main.equivalentFocalLengthMm
        val found = mutableListOf<Lens>()

        fun add(p: CameraProfile, magnification: Float, viaZoom: Boolean) {
            if (found.any { abs(it.magnification - magnification) / magnification < SAME_LENS }) return
            found += Lens(
                role = roleOf(magnification, facing),
                magnification = magnification,
                openId = if (viaZoom) main.id else p.id,
                physicalId = p.id,
                viaLogicalZoom = viaZoom,
                equivalentFocalLengthMm = p.equivalentFocalLengthMm,
            )
        }

        fun magnificationOf(p: CameraProfile): Float? {
            val a = p.equivalentFocalLengthMm ?: return null
            val b = mainEquivalent ?: return null
            return a / b
        }

        // Lenses inside the main logical camera: the phone switches between them as the zoom changes.
        main.physicalIds.mapNotNull(device::camera).filter { it.facing == facing }.forEach { p ->
            val m = magnificationOf(p) ?: return@forEach
            val reachable = main.zoomRatioRange?.contains(m) ?: (abs(m - 1f) < SAME_LENS)
            if (reachable) add(p, snapToMain(m), viaZoom = true)
        }
        // The main camera itself, if no physical lens already stands for it.
        add(main, 1f, viaZoom = false)
        // Lenses that must be opened as a separate camera.
        device.cameras.filter { it.openable && it.facing == facing && it.takesPhotos && it.id != main.id }
            .forEach { p -> magnificationOf(p)?.let { add(p, it, viaZoom = false) } }

        return found.sortedBy { it.magnification }
    }

    private fun snapToMain(m: Float) = if (abs(m - 1f) < SAME_LENS) 1f else m

    private fun roleOf(m: Float, facing: Facing) = when {
        facing == Facing.FRONT && abs(m - 1f) < SAME_LENS -> LensRole.FRONT
        m < 1f - SAME_LENS -> LensRole.ULTRAWIDE
        m >= LONG_TELE_FROM -> LensRole.LONG_TELEPHOTO
        m > 1.25f -> LensRole.TELEPHOTO
        else -> LensRole.MAIN
    }
}
