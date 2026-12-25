package app.prosensor.core

import app.prosensor.core.capability.SizePx
import app.prosensor.core.capture.*
import app.prosensor.core.capture.CaptureStep.*
import app.prosensor.core.stream.*
import org.junit.Assert.*
import org.junit.Test

class CaptureTest {
    @Test fun `ready camera shoots immediately, once`() {
        val s = CaptureSequencer(needsFocus = false, needsPrecapture = false)
        assertEquals(TAKE_PHOTO, s.start(0))
        assertEquals(WAIT, s.onResult(AfPhase.FOCUSED, AePhase.CONVERGED, 10))
    }

    @Test fun `stale focus results from before the trigger are ignored`() {
        val s = CaptureSequencer(true, false)
        assertEquals(TRIGGER_FOCUS, s.start(0))
        assertEquals(WAIT, s.onResult(AfPhase.FOCUSED, AePhase.CONVERGED, 10))
        s.onTriggerProcessed()
        assertEquals(WAIT, s.onResult(AfPhase.SCANNING, AePhase.CONVERGED, 40))
        assertEquals(TAKE_PHOTO, s.onResult(AfPhase.FOCUSED, AePhase.CONVERGED, 90))
    }

    @Test fun `focus then flash metering then photo`() {
        val s = CaptureSequencer(true, true)
        s.start(0); s.onTriggerProcessed()
        assertEquals(TRIGGER_PRECAPTURE, s.onResult(AfPhase.FOCUSED, AePhase.FLASH_REQUIRED, 50))
        assertEquals("before trigger", WAIT, s.onResult(AfPhase.FOCUSED, AePhase.FLASH_REQUIRED, 60))
        s.onTriggerProcessed()
        assertEquals("too early to be the answer", WAIT, s.onResult(AfPhase.FOCUSED, AePhase.CONVERGED, 80))
        assertEquals(WAIT, s.onResult(AfPhase.FOCUSED, AePhase.PRECAPTURE, 100))
        assertEquals(TAKE_PHOTO, s.onResult(AfPhase.FOCUSED, AePhase.FLASH_REQUIRED, 200))
    }

    @Test fun `a camera that never settles still takes the photo`() {
        val s = CaptureSequencer(true, true)
        s.start(0)
        assertEquals(TRIGGER_PRECAPTURE, s.onResult(AfPhase.SCANNING, AePhase.SEARCHING, 1_000))
        assertEquals(WAIT, s.onResult(AfPhase.SCANNING, AePhase.SEARCHING, 3_400))
        assertEquals(TAKE_PHOTO, s.onResult(AfPhase.SCANNING, AePhase.SEARCHING, 3_500))
    }

    @Test fun `basic cameras that report no 3A state do not hang`() {
        val s = CaptureSequencer(true, true)
        s.start(0); s.onTriggerProcessed()
        assertEquals(TRIGGER_PRECAPTURE, s.onResult(AfPhase.UNKNOWN, AePhase.UNKNOWN, 5))
        s.onTriggerProcessed()
        assertEquals(TAKE_PHOTO, s.onResult(AfPhase.UNKNOWN, AePhase.UNKNOWN, 10))
    }

    @Test fun `RAW frames pair in either order and strays are released`() {
        val freed = mutableListOf<String>(); val pairs = mutableListOf<Pair<String, String>>()
        val p = FramePairer<String, String>(2, { freed += it }, { i, m -> pairs += i to m })
        p.addImage(1, "i1"); p.addMetadata(1, "m1")
        p.addMetadata(2, "m2"); p.addImage(2, "i2")
        assertEquals(listOf("i1" to "m1", "i2" to "m2"), pairs)
        listOf(3L, 4L, 5L).forEach { p.addImage(it, "i$it") }
        assertEquals(listOf("i3"), freed)
        p.clear(); assertEquals(listOf("i3", "i4", "i5"), freed)
    }

    @Test fun `recovery backs off then gives up with a message`() {
        assertEquals(Recovery.RetryAfter(250), RecoveryPolicy.decide(CameraFault.DEVICE, 1))
        assertEquals(Recovery.RetryAfter(2000), RecoveryPolicy.decide(CameraFault.SERVICE, 4))
        assertTrue(RecoveryPolicy.decide(CameraFault.DEVICE, 5) is Recovery.GiveUp)
        assertEquals(Recovery.WaitUntilAvailable, RecoveryPolicy.decide(CameraFault.DISCONNECTED, 9))
        assertTrue(RecoveryPolicy.decide(CameraFault.DISABLED, 1) is Recovery.GiveUp)
    }

    @Test fun `storage estimate counts RAW and keeps a reserve`() {
        val jpeg = StreamPlan(SizePx(1440, 1080), SizePx(4000, 3000), PhotoFormat.JPEG, null)
        val raw = jpeg.copy(format = PhotoFormat.RAW_JPEG, rawSize = SizePx(4000, 3000))
        assertEquals(24_000_000, StorageRules.estimateBytes(raw, 95) - StorageRules.estimateBytes(jpeg, 95))
        assertEquals(0, StorageRules.shotsLeft(50L shl 20, 1000)); assertTrue(StorageRules.shotsLeft(8L shl 30, 7_200_000) > 1000)
    }
}
