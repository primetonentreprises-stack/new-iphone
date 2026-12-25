package app.prosensor

import android.content.res.Resources
import android.hardware.camera2.CameraMetadata
import app.prosensor.camera.LiveReading
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.CapabilityEngine
import app.prosensor.core.manual.ExposureScale
import app.prosensor.core.manual.FocusScale
import app.prosensor.core.manual.KelvinScale
import app.prosensor.core.manual.ManualExposure
import java.util.Locale
import kotlin.math.roundToInt

enum class CameraMode { PHOTO, PRO }

enum class Dial(val title: Int) {
    ISO(R.string.dial_iso), SHUTTER(R.string.dial_shutter), EV(R.string.dial_ev), FOCUS(R.string.dial_focus), WHITE_BALANCE(R.string.dial_white_balance)
}

/** What the photographer has taken over in Pro mode. Null means the phone decides. */
data class ProSettings(
    val exposure: ManualExposure? = null,
    val focusStep: Int? = null,
    val kelvin: Int? = null,
    val whiteBalanceMode: Int? = null,
    val open: Dial? = null,
)

/** Everything the interface needs to show one dial. [index] is the current position on its scale. */
class DialModel(
    val dial: Dial,
    val value: String,
    val isManual: Boolean,
    val isLocked: Boolean,
    val canLock: Boolean,
    val index: Int,
    val labels: List<String>,
    /** Why the dial cannot be used, or null when it can. */
    val unavailable: Int? = null,
)

object ProDials {
    private val PRESETS = listOf(
        CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT to R.string.wb_incandescent,
        CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT to R.string.wb_warm_fluorescent,
        CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT to R.string.wb_fluorescent,
        CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT to R.string.wb_daylight,
        CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to R.string.wb_cloudy,
        CameraMetadata.CONTROL_AWB_MODE_TWILIGHT to R.string.wb_twilight,
        CameraMetadata.CONTROL_AWB_MODE_SHADE to R.string.wb_shade,
    )

    fun presets(p: CameraProfile) = PRESETS.filter { it.first in p.whiteBalanceModes }
    fun focusScale(p: CameraProfile) = FocusScale(p.minFocusDistanceDiopters ?: 1f, p.focusDistanceQuality)
    private fun evSteps(p: CameraProfile, limit: Float) = if (p.evStep > 0f) (limit / p.evStep).roundToInt() else 0
    fun evAt(index: Int, p: CameraProfile, limit: Float) = (index - evSteps(p, limit)) * p.evStep

    /** Taking over one half of the exposure takes over both, starting from what the phone was using. */
    fun startingExposure(p: CameraProfile, live: LiveReading): ManualExposure {
        val isos = ExposureScale.isos(checkNotNull(p.isoRange)); val times = ExposureScale.times(checkNotNull(p.exposureTimeRangeNs))
        return ManualExposure(
            isos[ExposureScale.nearest(isos, (live.iso ?: isos.first()).toDouble())],
            times[ExposureScale.nearest(times, (live.exposureNs ?: 16_666_666L).toDouble())],
        )
    }

    fun model(d: Dial, ui: CameraUiState, live: LiveReading, r: Resources): DialModel? {
        val p = ui.profile ?: return null
        val pro = ui.pro
        val none = r.getString(R.string.dial_unknown)
        return when (d) {
            Dial.ISO -> {
                val scale = p.isoRange?.let(ExposureScale::isos).orEmpty()
                val now = pro.exposure?.iso ?: live.iso
                DialModel(d, now?.toString() ?: none, pro.exposure != null, ui.lockExposure, p.canLockExposure,
                    now?.let { ExposureScale.nearest(scale, it.toDouble()) } ?: 0, scale.map { it.toString() },
                    if (p.hasManualExposure) null else R.string.no_manual_exposure)
            }
            Dial.SHUTTER -> {
                val scale = p.exposureTimeRangeNs?.let(ExposureScale::times).orEmpty()
                val now = pro.exposure?.timeNs ?: live.exposureNs
                DialModel(d, now?.let(::time) ?: none, pro.exposure != null, ui.lockExposure, p.canLockExposure,
                    now?.let { ExposureScale.nearest(scale, it.toDouble()) } ?: 0, scale.map(::time),
                    if (p.hasManualExposure) null else R.string.no_manual_exposure)
            }
            Dial.EV -> {
                val n = evSteps(p, ui.evLimit)
                DialModel(d, ev(ui.ev), ui.ev != 0f, false, false, if (n > 0) (ui.ev / p.evStep).roundToInt() + n else 0,
                    List(2 * n + 1) { ev(evAt(it, p, ui.evLimit)) },
                    when { pro.exposure != null -> R.string.ev_needs_auto; n == 0 -> R.string.no_ev; else -> null })
            }
            Dial.FOCUS -> {
                val scale = focusScale(p)
                val step = pro.focusStep ?: live.focusDiopters?.let(scale::step)
                DialModel(d, if (p.hasManualFocus && step != null) scale.label(step) else r.getString(R.string.dial_auto), pro.focusStep != null,
                    ui.lockFocus, p.hasAutoFocus, step ?: 0, List(FocusScale.STEPS + 1, scale::label),
                    if (p.hasManualFocus) null else R.string.no_manual_focus)
            }
            Dial.WHITE_BALANCE -> if (p.hasManualWhiteBalance) {
                val k = pro.kelvin ?: live.kelvin
                DialModel(d, k?.let { "${it}K" } ?: r.getString(R.string.dial_auto), pro.kelvin != null, ui.lockWhiteBalance, p.canLockWhiteBalance,
                    ExposureScale.nearest(KelvinScale.VALUES, (k ?: 5500).toDouble()), KelvinScale.VALUES.map { "${it}K" })
            } else {
                val names = presets(p)
                val at = names.indexOfFirst { it.first == pro.whiteBalanceMode }
                DialModel(d, if (at >= 0) r.getString(names[at].second) else r.getString(R.string.dial_auto), at >= 0, ui.lockWhiteBalance,
                    p.canLockWhiteBalance, at.coerceAtLeast(0), names.map { r.getString(it.second) },
                    if (names.isEmpty()) R.string.no_manual_wb else null)
            }
        }
    }

    private fun time(ns: Long) = CapabilityEngine.shutter(ns).removeSuffix(" s").let { if (it.startsWith("1/")) it else "${it}s" }
    private fun ev(v: Float) = if (v == 0f) "0" else String.format(Locale.US, "%+.1f", v)
}
