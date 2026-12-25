package app.prosensor.camera

import android.location.Location
import android.net.Uri
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capture.AfPhase
import app.prosensor.core.manual.ManualExposure
import app.prosensor.core.stream.StreamPlan

enum class FlashSetting { OFF, AUTO, ON, TORCH }

/** Which camera to run, and with which streams. */
data class SessionRequest(val profile: CameraProfile, val plan: StreamPlan)

/** Settings that can change while the preview runs, without restarting it. */
data class Controls(
    val zoom: Float = 1f,
    val evIndex: Int = 0,
    val flash: FlashSetting = FlashSetting.OFF,
    /** Null leaves the exposure to the phone. */
    val exposure: ManualExposure? = null,
    /** Lens position in diopters. Null leaves focus to the phone. */
    val focusDiopters: Float? = null,
    val whiteBalance: WhiteBalanceSetting = WhiteBalanceSetting.Auto,
    val lockExposure: Boolean = false,
    val lockFocus: Boolean = false,
    val lockWhiteBalance: Boolean = false,
)

sealed interface WhiteBalanceSetting {
    data object Auto : WhiteBalanceSetting
    data class Kelvin(val value: Int) : WhiteBalanceSetting
    /** One of the phone's own presets, for cameras that do not accept a color temperature. */
    data class Preset(val awbMode: Int) : WhiteBalanceSetting
}

data class ShotSettings(val deviceDegrees: Int, val jpegQuality: Int, val location: Location? = null)

/** What the camera is really doing, as reported with each frame. */
data class LiveReading(
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val focus: AfPhase = AfPhase.UNKNOWN,
    val activePhysicalId: String? = null,
    val focusDiopters: Float? = null,
    /** The color temperature automatic white balance settled on, where the phone reports enough to tell. */
    val kelvin: Int? = null,
)

sealed interface EngineState {
    data object Idle : EngineState
    data object Starting : EngineState
    data class Running(val cameraId: String, val plan: StreamPlan) : EngineState
    /** Another app has the camera. The engine resumes by itself. */
    data object Interrupted : EngineState
    data class Failed(val message: String) : EngineState
}

sealed interface EngineEvent {
    /** The sensor has started exposing: the moment for shutter feedback. */
    data class Exposed(val exposureMs: Long) : EngineEvent
    data class Saved(val uri: Uri, val withRaw: Boolean) : EngineEvent
    data class ShotFailed(val message: String) : EngineEvent
    data class Notice(val message: String) : EngineEvent
    data object FocusReset : EngineEvent
}
