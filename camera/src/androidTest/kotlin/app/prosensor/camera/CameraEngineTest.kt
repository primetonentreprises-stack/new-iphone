package app.prosensor.camera

import android.Manifest
import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.provider.MediaStore
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.prosensor.core.capability.CameraCapability
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.CapabilityEngine
import app.prosensor.core.capability.DeviceProfile
import app.prosensor.core.capability.Facing
import app.prosensor.core.manual.ManualExposure
import app.prosensor.core.stream.AspectRatio
import app.prosensor.core.stream.PhotoFormat
import app.prosensor.core.stream.StreamPlanner
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Runs against the real camera of a connected phone. An emulator's fake camera proves little. */
@RunWith(AndroidJUnit4::class)
class CameraEngineTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver: ContentResolver = context.contentResolver
    private val startedAt = System.currentTimeMillis()
    private lateinit var device: DeviceProfile
    private lateinit var engine: CameraEngine
    private val textures = mutableListOf<Pair<SurfaceTexture, Surface>>()

    @Before fun setUp() {
        device = DeviceProber(context).probe()
        engine = CameraEngine(context, PhotoStore(context))
    }

    @After fun tearDown() {
        engine.release()
        Thread.sleep(1_500) // A RAW file can still be on its way to disk.
        // Android only lets a test remove files that it created itself, so other photos are safe.
        resolver.delete(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'PRO_%' AND ${MediaStore.MediaColumns.DATE_ADDED} >= ?", arrayOf("${startedAt / 1000}"),
        )
        textures.forEach { (t, s) -> s.release(); t.release() }
    }

    private fun run(c: CameraProfile, format: PhotoFormat = PhotoFormat.JPEG, aspect: AspectRatio = AspectRatio.FOUR_THREE) {
        val plan = checkNotNull(StreamPlanner.plan(c, aspect, format))
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(plan.previewSize.width, plan.previewSize.height) }
        val surface = Surface(texture)
        textures += texture to surface
        engine.start(SessionRequest(c, plan))
        engine.setSurface(surface, plan.previewSize.width, plan.previewSize.height)
        runBlocking { withTimeout(10_000) { engine.state.first { it is EngineState.Running && it.cameraId == c.id && it.plan.previewSize == plan.previewSize } } }
    }

    private fun shoot(): EngineEvent.Saved = runBlocking {
        withTimeout(20_000) {
            val result = async { engine.events.first { it is EngineEvent.Saved || it is EngineEvent.ShotFailed } }
            yield() // Lets the collector subscribe before the shutter is pressed.
            engine.takePhoto(ShotSettings(deviceDegrees = 0, jpegQuality = 95))
            val event = result.await()
            assertTrue("Got $event", event is EngineEvent.Saved)
            event as EngineEvent.Saved
        }
    }

    /** Requests are queued. This waits for them, so that a leftover state is not taken for a new one. */
    private fun settle() {
        engine.stop()
        val unused = SurfaceTexture(false).also { textures += it to Surface(it) }
        engine.clearSurface(textures.last().second)
        check(!unused.isReleased && engine.state.value == EngineState.Idle)
    }

    private fun rear() = checkNotNull(device.primary(Facing.BACK)) { "This phone has no rear camera" }

    @Test fun probeFindsACameraAndReachesAVerdictOnEveryFeature() {
        assertTrue(device.cameras.any { it.openable && it.takesPhotos })
        assertTrue(CapabilityEngine.assess(device).features.all { it.detail.isNotBlank() })
    }

    @Test fun photoHasThePlannedSizeAndExposureData() {
        val c = rear()
        run(c)
        val uri = shoot().uri
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val planned = checkNotNull(StreamPlanner.plan(c, AspectRatio.FOUR_THREE, PhotoFormat.JPEG)).stillSize
        assertEquals(planned.area, bounds.outWidth.toLong() * bounds.outHeight)
        val exif = resolver.openInputStream(uri).use { android.media.ExifInterface(checkNotNull(it)) }
        assertNotNull(exif.getAttribute(android.media.ExifInterface.TAG_EXPOSURE_TIME))
    }

    @Test fun rawCaptureSavesAPhoto() {
        val c = rear()
        assumeTrue("The main camera has no RAW", c.has(CameraCapability.RAW))
        run(c, PhotoFormat.RAW_JPEG)
        assertTrue(shoot().withRaw)
    }

    private fun exif(saved: EngineEvent.Saved) =
        resolver.openInputStream(saved.uri).use { android.media.ExifInterface(checkNotNull(it)) }

    @Test fun manualExposureIsWhatThePhotoWasTakenWith() {
        val c = rear()
        assumeTrue("The main camera has no manual exposure", c.hasManualExposure)
        run(c)
        val iso = checkNotNull(c.isoRange).min * 2
        val time = 1_000_000_000L / 50
        engine.setControls(Controls(exposure = ManualExposure(iso, time)))
        val e = exif(shoot())
        assertEquals(iso, e.getAttributeInt(android.media.ExifInterface.TAG_ISO_SPEED_RATINGS, 0))
        assertEquals(0.02, e.getAttributeDouble(android.media.ExifInterface.TAG_EXPOSURE_TIME, 0.0), 0.002)
    }

    @Test fun manualFocusReachesTheLens() {
        val c = rear()
        assumeTrue("The main camera has no manual focus", c.hasManualFocus)
        run(c)
        val wanted = checkNotNull(c.minFocusDistanceDiopters) / 2
        engine.setControls(Controls(focusDiopters = wanted))
        runBlocking { withTimeout(5_000) { engine.live.first { r -> r.focusDiopters?.let { abs(it - wanted) < wanted * 0.15f } == true } } }
        shoot()
    }

    @Test fun manualWhiteBalanceAndLocksStillTakePhotos() {
        run(rear())
        engine.setControls(Controls(whiteBalance = WhiteBalanceSetting.Kelvin(3200)))
        shoot()
        engine.setControls(Controls(lockExposure = true, lockFocus = true, lockWhiteBalance = true))
        shoot()
        engine.setControls(Controls())
        shoot()
    }

    @Test fun rawOnlySavesASingleDng() {
        val c = rear()
        assumeTrue("The main camera has no RAW", c.has(CameraCapability.RAW))
        run(c, PhotoFormat.RAW)
        assertEquals("image/x-adobe-dng", resolver.getType(shoot().uri))
    }

    @Test fun flashShotCompletes() {
        assumeTrue(rear().hasFlash)
        run(rear())
        engine.setControls(Controls(flash = FlashSetting.ON))
        shoot()
    }

    @Test fun everyOpenableCameraCanTakeAPhotoInTurn() {
        device.cameras.filter { it.openable && it.takesPhotos }.forEach { run(it); shoot() }
    }

    @Test fun rapidStartAndStopEndsInAWorkingCamera() {
        val c = rear()
        val plan = checkNotNull(StreamPlanner.plan(c, AspectRatio.FOUR_THREE, PhotoFormat.JPEG))
        // Deliberately without waiting, so that stops land while the camera is still opening.
        repeat(8) { engine.start(SessionRequest(c, plan)); Thread.sleep(40L * it); engine.stop() }
        settle()
        run(c)
        shoot()
    }

    @Test fun losingTheSurfaceIsRecoverable() {
        val c = rear()
        run(c)
        engine.clearSurface(textures.last().second)
        run(c)
        shoot()
    }

    @Test fun shootingWithoutACameraReportsAFailure() = runBlocking {
        withTimeout(5_000) {
            val failure = async { engine.events.filterIsInstance<EngineEvent.ShotFailed>().first() }
            yield()
            engine.takePhoto(ShotSettings(0, 95))
            assertTrue(failure.await().message.isNotBlank())
        }
    }
}
