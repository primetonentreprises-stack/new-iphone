package app.prosensor.core.capture

import app.prosensor.core.stream.PhotoFormat
import app.prosensor.core.stream.StreamPlan

/** What to do after the camera fails or another app takes it. */
sealed interface Recovery {
    data class RetryAfter(val delayMs: Long) : Recovery
    data object WaitUntilAvailable : Recovery
    data class GiveUp(val message: String) : Recovery
}

/** The error codes of CameraDevice.StateCallback. */
enum class CameraFault { IN_USE, TOO_MANY_IN_USE, DISABLED, DEVICE, SERVICE, DISCONNECTED }

object RecoveryPolicy {
    private const val MAX_RETRIES = 4

    fun decide(fault: CameraFault, failuresInARow: Int): Recovery = when (fault) {
        CameraFault.IN_USE, CameraFault.TOO_MANY_IN_USE, CameraFault.DISCONNECTED -> Recovery.WaitUntilAvailable
        CameraFault.DISABLED -> Recovery.GiveUp("Camera use is turned off on this phone, by a setting or by your organization.")
        CameraFault.DEVICE, CameraFault.SERVICE ->
            if (failuresInARow <= MAX_RETRIES) Recovery.RetryAfter(250L shl (failuresInARow - 1).coerceAtLeast(0))
            else Recovery.GiveUp("The camera keeps failing. Close other camera apps, or restart the phone.")
    }
}

object StorageRules {
    private const val RESERVE_BYTES = 100L * 1024 * 1024

    /** Deliberately on the high side, so that a photo is never cut short. */
    fun estimateBytes(plan: StreamPlan, jpegQuality: Int): Long {
        val perPixel = if (jpegQuality >= 95) 0.6 else 0.35
        val main = (plan.stillSize.area * if (plan.format == PhotoFormat.HEIF) perPixel * 0.6 else perPixel).toLong()
        return main + (plan.rawSize?.let { it.area * 2 } ?: 0L)
    }

    fun shotsLeft(freeBytes: Long, bytesPerShot: Long): Long =
        if (bytesPerShot <= 0) 0 else ((freeBytes - RESERVE_BYTES) / bytesPerShot).coerceAtLeast(0)
}
