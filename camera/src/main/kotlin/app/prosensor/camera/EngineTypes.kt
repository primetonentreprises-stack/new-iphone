package app.prosensor.camera

import android.location.Location
import android.net.Uri
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capture.AfPhase
import app.prosensor.core.stream.StreamPlan

enum class FlashSetting { OFF, AUTO, ON, TORCH }

/** Which camera to run, and with which streams. */
data class SessionRequest(val profile: CameraProfile, val plan: StreamPlan)

/** Settings that can change while the preview runs, without restarting it. */
data class Controls(val zoom: Float = 1f, val evIndex: Int = 0, val flash: FlashSetting = FlashSetting.OFF)

data class ShotSettings(val deviceDegrees: Int, val jpegQuality: Int, val location: Location? = null)

/** What the camera is really doing, as reported with each frame. */
data class LiveReading(
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val focus: AfPhase = AfPhase.UNKNOWN,
    val activePhysicalId: String? = null,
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
    data object Exposed : EngineEvent
    data class Saved(val uri: Uri, val withRaw: Boolean) : EngineEvent
    data class ShotFailed(val message: String) : EngineEvent
    data class Notice(val message: String) : EngineEvent
    data object FocusReset : EngineEvent
}
