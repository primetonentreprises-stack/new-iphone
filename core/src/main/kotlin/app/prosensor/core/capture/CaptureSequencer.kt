package app.prosensor.core.capture

enum class AfPhase { INACTIVE, SCANNING, FOCUSED, NOT_FOCUSED, UNKNOWN }
enum class AePhase { SEARCHING, CONVERGED, FLASH_REQUIRED, PRECAPTURE, UNKNOWN }

enum class CaptureStep { WAIT, TRIGGER_FOCUS, TRIGGER_PRECAPTURE, TAKE_PHOTO }

/**
 * Decides when to press the electronic shutter.
 *
 * If focus is already good and no flash is needed the photo is taken at once. Otherwise focus is
 * locked first, then the flash is metered with a pre-flash. Every wait has a time limit: a slightly
 * soft photo is better than one that is never taken.
 */
class CaptureSequencer(
    private val needsFocus: Boolean,
    private val needsPrecapture: Boolean,
    private val focusTimeoutMs: Long = 1_000,
    private val precaptureTimeoutMs: Long = 2_500,
) {
    private enum class Stage { IDLE, FOCUSING, METERING, DONE }

    private var stage = Stage.IDLE
    private var stageStartedAt = 0L
    /** Results already in the pipeline describe the camera before the trigger, so they are ignored. */
    private var triggerSeen = false
    private var sawPrecapture = false

    fun start(nowMs: Long): CaptureStep = when {
        needsFocus -> enter(Stage.FOCUSING, nowMs, CaptureStep.TRIGGER_FOCUS)
        else -> afterFocus(nowMs)
    }

    /** Call when the request that carried the trigger has been processed by the camera. */
    fun onTriggerProcessed() { triggerSeen = true }

    fun onResult(af: AfPhase, ae: AePhase, nowMs: Long): CaptureStep {
        val waited = nowMs - stageStartedAt
        return when (stage) {
            Stage.FOCUSING -> {
                val settled = triggerSeen && (af == AfPhase.FOCUSED || af == AfPhase.NOT_FOCUSED || af == AfPhase.UNKNOWN)
                if (settled || waited >= focusTimeoutMs) afterFocus(nowMs) else CaptureStep.WAIT
            }
            Stage.METERING -> {
                if (triggerSeen && ae == AePhase.PRECAPTURE) sawPrecapture = true
                val finished = triggerSeen && (ae == AePhase.UNKNOWN ||
                    ((ae == AePhase.CONVERGED || ae == AePhase.FLASH_REQUIRED) && (sawPrecapture || waited >= QUICK_METERING_MS)))
                if (finished || waited >= precaptureTimeoutMs) finish() else CaptureStep.WAIT
            }
            Stage.IDLE, Stage.DONE -> CaptureStep.WAIT
        }
    }

    private fun afterFocus(nowMs: Long) =
        if (needsPrecapture) enter(Stage.METERING, nowMs, CaptureStep.TRIGGER_PRECAPTURE) else finish()

    private fun enter(next: Stage, nowMs: Long, step: CaptureStep): CaptureStep {
        stage = next; stageStartedAt = nowMs; triggerSeen = false; sawPrecapture = false
        return step
    }

    private fun finish(): CaptureStep { stage = Stage.DONE; return CaptureStep.TAKE_PHOTO }

    private companion object {
        /** Some cameras finish metering too fast for the precapture state to show up in a result. */
        const val QUICK_METERING_MS = 300L
    }
}
