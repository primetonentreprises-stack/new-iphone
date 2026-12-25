package app.prosensor.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.Facing
import app.prosensor.core.capability.SizePx
import app.prosensor.core.capture.AePhase
import app.prosensor.core.capture.AfPhase
import app.prosensor.core.capture.CameraFault
import app.prosensor.core.capture.CaptureSequencer
import app.prosensor.core.capture.CaptureStep
import app.prosensor.core.capture.FramePairer
import app.prosensor.core.capture.Recovery
import app.prosensor.core.capture.RecoveryPolicy
import app.prosensor.core.geometry.Geometry
import app.prosensor.core.geometry.RectPx
import app.prosensor.core.manual.ColorCalibration
import app.prosensor.core.manual.ColorGains
import app.prosensor.core.manual.ExposureScale
import app.prosensor.core.manual.ManualExposure
import app.prosensor.core.manual.WhiteBalance
import app.prosensor.core.stream.PhotoFormat
import app.prosensor.core.stream.StreamPlan
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the camera: opens it, keeps the preview going, takes photos and recovers from failures.
 *
 * The caller only says what it wants (a camera, a surface, some controls). [reconcile] then takes
 * whatever steps lead from the current situation to that one. Android reports camera events late
 * and in surprising orders, and working toward a goal survives that better than a fixed script.
 *
 * Every private field and method is used on one camera thread only, so no locking is needed.
 */
class CameraEngine(context: Context, private val store: PhotoStore) {
    private val manager = context.applicationContext.getSystemService(CameraManager::class.java)
    private val dngWriter = DngWriter(manager)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    /** Two threads, so a slow DNG does not hold up the next JPEG. */
    private val diskIo = Executors.newFixedThreadPool(2)

    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _live = MutableStateFlow(LiveReading())
    val live: StateFlow<LiveReading> = _live.asStateFlow()
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    // What the caller wants.
    private var wanted: SessionRequest? = null
    private var surface: Surface? = null
    private var surfaceSize: SizePx? = null
    private var controls = Controls()
    private var focusPoint: FocusPoint? = null

    // What exists now.
    private var openingId: String? = null
    private var device: CameraDevice? = null
    /** A camera no longer wanted, kept open for a moment until its last photos have arrived. */
    private var parked: CameraDevice? = null
    private var active: ActiveSession? = null
    private var configuring: SessionKey? = null
    private var waitingForCamera = false
    private var failures = 0
    /** Set when this camera refused the RAW + JPEG combination it advertised. */
    private var rawRefusedBy: String? = null

    // Taking photos.
    private var sequencer: CaptureSequencer? = null
    private var sequencerShot: ShotSettings? = null
    private var focusLockedForShot = false
    private var queuedShot: ShotSettings? = null
    private val shots = mutableListOf<Shot>()
    private var lastAf = AfPhase.UNKNOWN
    private var lastAe = AePhase.UNKNOWN
    private var frames = 0L
    /** The last thing automatic white balance decided, which manual settings start from. */
    private var autoColor: AutoColor? = null
    private class AutoColor(val cameraId: String, val gains: ColorGains, val transform: ColorSpaceTransform?, val model: WhiteBalance)

    private data class FocusPoint(val u: Float, val v: Float, val displayDegrees: Int)
    private data class SessionKey(val cameraId: String, val plan: StreamPlan, val surface: Surface)
    private class ActiveSession(
        val key: SessionKey, val request: SessionRequest, val session: CameraCaptureSession,
        val still: HeldReader, val raw: HeldReader?, val pairer: FramePairer<Image, TotalCaptureResult>?,
    )
    /** One press of the shutter, which can produce two files. */
    private class Shot(val name: String, val takenAtMs: Long, val settings: ShotSettings, val rotation: Int, val withRaw: Boolean) {
        var timestamp = 0L
        /** False when only the RAW file is wanted. The camera makes a JPEG anyway, which is thrown away. */
        var keepsJpeg = true
        var mainArrived = false
        var rawArrived = false
        var filesLeft = if (withRaw) 2 else 1
        var uri: Uri? = null
    }

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            if (waitingForCamera && cameraId == wanted?.profile?.id) reconcile()
        }
    }

    init { manager.registerAvailabilityCallback(availability, handler) }

    // ---- What the app can ask for ------------------------------------------------------------

    fun start(request: SessionRequest) = onCameraThread {
        if (request.profile.id != wanted?.profile?.id) focusPoint = null
        wanted = request
        failures = 0
        reconcile()
    }

    fun stop() = onCameraThread {
        wanted = null
        focusPoint = null
        queuedShot = null
        sequencer = null
        reconcile()
    }

    fun setSurface(newSurface: Surface, width: Int, height: Int) = onCameraThread {
        surface = newSurface
        surfaceSize = SizePx(width, height)
        reconcile()
    }

    /** Returns only once the camera has let go of the surface, as Android requires. */
    fun clearSurface(old: Surface) {
        val released = CountDownLatch(1)
        handler.post {
            if (surface === old) { surface = null; surfaceSize = null; reconcile() }
            released.countDown()
        }
        released.await(700, TimeUnit.MILLISECONDS)
    }

    private val pendingControls = AtomicReference<Controls?>()

    /** Pinching sends many updates a second. Only the newest one is applied. */
    fun setControls(new: Controls) {
        if (pendingControls.getAndSet(new) != null) return
        onCameraThread {
            val old = controls
            controls = pendingControls.getAndSet(null) ?: return@onCameraThread
            if (focusPoint != null) scheduleFocusReset()
            updatePreview()
            if (old.lockFocus != controls.lockFocus && active?.request?.profile?.hasAutoFocus == true) {
                trigger(
                    CaptureRequest.CONTROL_AF_TRIGGER,
                    if (controls.lockFocus) CameraMetadata.CONTROL_AF_TRIGGER_START else CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, null,
                )
            }
        }
    }

    /** [u] and [v] run from 0 to 1 across the visible preview. */
    fun focusAt(u: Float, v: Float, displayDegrees: Int) = onCameraThread {
        val s = active ?: return@onCameraThread
        if (sequencer != null) return@onCameraThread
        focusPoint = FocusPoint(u, v, displayDegrees)
        lastAf = AfPhase.SCANNING
        updatePreview()
        if (s.request.profile.hasAutoFocus && controls.focusDiopters == null) {
            trigger(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, null)
            trigger(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START, null)
        }
        scheduleFocusReset()
    }

    /** A press while the camera is busy is remembered and taken next. Only the latest one is kept. */
    fun takePhoto(settings: ShotSettings) = onCameraThread {
        when {
            active == null -> _events.tryEmit(EngineEvent.ShotFailed("The camera is not ready yet."))
            !hasRoom() -> queuedShot = settings
            else -> beginShot(settings)
        }
    }

    fun release() {
        stop()
        onCameraThread {
            manager.unregisterAvailabilityCallback(availability)
            // Leaves time for photos on their way to disk.
            handler.postDelayed({ diskIo.shutdown(); thread.quitSafely() }, CLOSE_LIMIT_MS * 2)
        }
    }

    // ---- Getting from here to there ----------------------------------------------------------

    private val retry = Runnable { reconcile() }

    private fun reconcile() {
        handler.removeCallbacks(retry)
        val want = wanted
        if (want == null) {
            waitingForCamera = false
            closeSession(); closeDevice()
            _state.value = EngineState.Idle
            return
        }
        val open = device
        if (open != null && open.id != want.profile.id) { closeSession(); closeDevice() }
        if (device == null && parked?.id == want.profile.id) { device = parked; parked = null }
        if (device == null) {
            if (parked != null) {
                // The old camera still holds the preview surface while its last photo arrives.
                _state.value = EngineState.Starting
                handler.postDelayed(retry, 60)
            } else if (openingId == null) open(want.profile.id)
            return
        }

        val target = surface?.takeIf { it.isValid && surfaceSize == want.plan.previewSize }
        val plan = if (rawRefusedBy == want.profile.id) want.plan.withoutRaw() else want.plan
        val key = target?.let { SessionKey(want.profile.id, plan, it) }
        if (key != null && (active?.key == key || configuring == key)) return
        closeSession()
        if (key != null) createSession(checkNotNull(device), want, key)
        else _state.value = EngineState.Starting
    }

    @SuppressLint("MissingPermission") // The app asks first; a refusal arrives as SecurityException.
    private fun open(id: String) {
        openingId = id
        waitingForCamera = false
        _state.value = EngineState.Starting
        try {
            manager.openCamera(id, executor, deviceCallback)
        } catch (e: CameraAccessException) {
            openingId = null
            onFault(
                when (e.reason) {
                    CameraAccessException.CAMERA_IN_USE -> CameraFault.IN_USE
                    CameraAccessException.MAX_CAMERAS_IN_USE -> CameraFault.TOO_MANY_IN_USE
                    CameraAccessException.CAMERA_DISABLED -> CameraFault.DISABLED
                    CameraAccessException.CAMERA_DISCONNECTED -> CameraFault.DISCONNECTED
                    else -> CameraFault.DEVICE
                }
            )
        } catch (e: SecurityException) {
            openingId = null
            _state.value = EngineState.Failed("Camera permission is off.")
        } catch (e: IllegalArgumentException) {
            openingId = null
            Log.e(TAG, "Camera $id no longer exists", e)
            _state.value = EngineState.Failed("This camera is no longer available.")
        }
    }

    private val deviceCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            openingId = null
            device = camera
            reconcile() // Closes it again if the wish changed while it was opening.
        }

        override fun onDisconnected(camera: CameraDevice) = lost(camera, CameraFault.DISCONNECTED)

        override fun onError(camera: CameraDevice, error: Int) = lost(
            camera,
            when (error) {
                ERROR_CAMERA_IN_USE -> CameraFault.IN_USE
                ERROR_MAX_CAMERAS_IN_USE -> CameraFault.TOO_MANY_IN_USE
                ERROR_CAMERA_DISABLED -> CameraFault.DISABLED
                ERROR_CAMERA_SERVICE -> CameraFault.SERVICE
                else -> CameraFault.DEVICE
            }
        )

        private fun lost(camera: CameraDevice, fault: CameraFault) {
            Log.w(TAG, "Camera ${camera.id} lost: $fault")
            camera.close()
            if (parked === camera) parked = null
            val wasOpening = device == null && openingId == camera.id
            if (wasOpening) openingId = null
            // A late report about a camera that was already replaced must not disturb the new one.
            if (device !== camera && !wasOpening) return
            device = null
            abandonSession()
            if (wanted != null) onFault(fault)
        }
    }

    private fun onFault(fault: CameraFault) {
        failures++
        when (val r = RecoveryPolicy.decide(fault, failures)) {
            is Recovery.RetryAfter -> { _state.value = EngineState.Starting; handler.postDelayed(retry, r.delayMs) }
            is Recovery.GiveUp -> _state.value = EngineState.Failed(r.message)
            Recovery.WaitUntilAvailable -> {
                waitingForCamera = true
                _state.value = EngineState.Interrupted
                // Android sends no notice when the limit was the number of open cameras.
                handler.postDelayed(retry, AVAILABILITY_POLL_MS)
            }
        }
    }

    private fun createSession(camera: CameraDevice, want: SessionRequest, key: SessionKey) {
        configuring = key
        _state.value = EngineState.Starting
        val plan = key.plan
        val stillFormat = if (plan.format == PhotoFormat.HEIF) ImageFormat.HEIC else ImageFormat.JPEG
        val still = HeldReader(ImageReader.newInstance(plan.stillSize.width, plan.stillSize.height, stillFormat, MAX_IN_FLIGHT + 1))
        val raw = plan.rawSize?.let { HeldReader(ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, MAX_IN_FLIGHT + 1)) }
        fun dropReaders() { still.close(); raw?.close() }

        val outputs = listOfNotNull(key.surface, still.reader.surface, raw?.reader?.surface).map { OutputConfiguration(it) }
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (configuring !== key) { session.close(); dropReaders(); return }
                configuring = null
                activate(ActiveSession(key, want, session, still, raw, raw?.let { pairerFor(it, key.cameraId) }))
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                dropReaders()
                if (configuring !== key) return
                configuring = null
                if (raw != null) refuseRaw(key.cameraId) else onFault(CameraFault.DEVICE)
            }
        }
        try {
            val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, callback)
            if (raw != null && !isSupported(camera, config)) {
                dropReaders(); configuring = null
                refuseRaw(key.cameraId)
            } else camera.createCaptureSession(config)
        } catch (e: Exception) {
            Log.e(TAG, "Could not start a session on camera ${key.cameraId}", e)
            dropReaders(); configuring = null
            // The device may be in an unknown state, so the retry begins by reopening it.
            closeDevice()
            onFault(CameraFault.DEVICE)
        }
    }

    private fun isSupported(camera: CameraDevice, config: SessionConfiguration): Boolean =
        try { camera.isSessionConfigurationSupported(config) }
        catch (e: UnsupportedOperationException) { true } // This phone cannot answer; just try it.

    private fun refuseRaw(cameraId: String) {
        rawRefusedBy = cameraId
        _events.tryEmit(EngineEvent.Notice("This camera could not start RAW, so photos are saved as JPEG only."))
        reconcile()
    }

    private fun activate(s: ActiveSession) {
        active = s
        s.still.reader.setOnImageAvailableListener({ onStillImage(s, it) }, handler)
        s.raw?.reader?.setOnImageAvailableListener({ onRawImage(s, it) }, handler)
        lastAf = AfPhase.UNKNOWN; lastAe = AePhase.UNKNOWN
        updatePreview()
        _state.value = EngineState.Running(s.key.cameraId, s.key.plan)
    }

    /** Orderly end: photos already exposed still arrive and are saved. */
    private fun closeSession() {
        configuring = null
        val s = active ?: return
        active = null
        sequencer = null; sequencerShot = null; focusLockedForShot = false; queuedShot = null
        try { s.session.close() } catch (e: Exception) { Log.w(TAG, "Session was already closed", e) }
        s.still.closeWhenIdle(); s.raw?.closeWhenIdle()
        // By then every photo has been saved or given up on.
        handler.postDelayed({ s.pairer?.clear(); s.still.close(); s.raw?.close() }, shotTimeoutMs())
    }

    /** The camera is gone, so photos not yet received will never arrive. */
    private fun abandonSession() {
        val s = active
        closeSession()
        shots.filter { !it.mainArrived }.forEach { fail(it, "The camera stopped before the photo was finished.") }
        s?.still?.close()
        s?.pairer?.clear()
    }

    private fun closeDevice() {
        val camera = device ?: return
        device = null
        parked?.close()
        parked = camera
        closeWhenPhotosArrive(camera, SystemClock.elapsedRealtime() + CLOSE_LIMIT_MS + exposureMs() * 2)
    }

    /** Closing the camera cancels photos in progress, so it waits briefly for them. */
    private fun closeWhenPhotosArrive(camera: CameraDevice, deadline: Long) {
        if (parked !== camera) return // Taken back into use, or already closed.
        if (shots.none { !it.mainArrived } || SystemClock.elapsedRealtime() >= deadline) { parked = null; camera.close() }
        else handler.postDelayed({ closeWhenPhotosArrive(camera, deadline) }, 50)
    }

    // ---- Preview, exposure and focus ---------------------------------------------------------

    private fun updatePreview() {
        val s = active ?: return
        attempt("update the preview") {
            s.session.setRepeatingRequest(previewRequest(s).build(), previewCallback, handler)
        }
    }

    private fun previewRequest(s: ActiveSession): CaptureRequest.Builder =
        s.session.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(s.key.surface)
            applyControls(this, s.request.profile, s.key.plan, isPhoto = false)
        }

    private fun manualExposure(p: CameraProfile): ManualExposure? = controls.exposure?.takeIf { p.hasManualExposure }
    private fun exposureMs(): Long = (controls.exposure?.timeNs ?: 0L) / 1_000_000
    private fun shotTimeoutMs(): Long = SHOT_TIMEOUT_MS + exposureMs() * 3

    /** The same settings go to the preview and the photo, so the photo looks like the preview. */
    private fun applyControls(b: CaptureRequest.Builder, p: CameraProfile, plan: StreamPlan, isPhoto: Boolean) {
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        val point = focusPoint
        val focus = controls.focusDiopters?.takeIf { p.hasManualFocus }
        if (focus != null) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focus.coerceIn(0f, p.minFocusDistanceDiopters ?: 0f))
        } else if (p.hasAutoFocus && (point != null || !p.hasContinuousPictureFocus)) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        } else if (p.hasContinuousPictureFocus) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        val flash = if (p.hasFlash) controls.flash else FlashSetting.OFF
        val manual = manualExposure(p)
        if (manual != null) applyManualExposure(b, p, manual, flash, isPhoto)
        else b.set(
            CaptureRequest.CONTROL_AE_MODE,
            when (flash) {
                FlashSetting.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                FlashSetting.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                FlashSetting.OFF, FlashSetting.TORCH -> CameraMetadata.CONTROL_AE_MODE_ON
            }
        )
        if (manual == null) b.set(
            CaptureRequest.FLASH_MODE,
            if (flash == FlashSetting.TORCH) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
        )
        b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, controls.evIndex.coerceIn(p.evIndexRange.min, p.evIndexRange.max))

        if (p.canLockExposure) b.set(CaptureRequest.CONTROL_AE_LOCK, controls.lockExposure && manual == null)
        applyWhiteBalance(b, p)

        val visible = applyZoom(b, p)
        if (point != null) {
            val rotation = Geometry.previewRotation(p.sensorOrientation, point.displayDegrees, p.facing)
            fun area(fraction: Float) = arrayOf(
                Geometry.tapToSensor(
                    point.u, point.v, rotation, p.facing == Facing.FRONT, visible,
                    plan.previewSize.width.toFloat() / plan.previewSize.height, fraction,
                ).let { MeteringRectangle(it.left, it.top, it.width, it.height, MeteringRectangle.METERING_WEIGHT_MAX - 1) }
            )
            if (p.maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, area(0.12f))
            // Metering a larger area than focus avoids brightness jumps from small highlights.
            if (p.maxAeRegions > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, area(0.2f))
        }
    }

    private fun applyManualExposure(b: CaptureRequest.Builder, p: CameraProfile, wanted: ManualExposure, flash: FlashSetting, isPhoto: Boolean) {
        val iso = p.isoRange ?: return
        val time = p.exposureTimeRangeNs ?: return
        val e = if (isPhoto) wanted else ExposureScale.forPreview(wanted, iso)
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.SENSOR_SENSITIVITY, e.iso.coerceIn(iso.min, iso.max))
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, e.timeNs.coerceIn(time.min, time.max))
        // A frame cannot be shorter than its exposure. 30 per second is enough otherwise.
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(e.timeNs, 33_333_333L))
        b.set(
            CaptureRequest.FLASH_MODE,
            when {
                flash == FlashSetting.TORCH -> CameraMetadata.FLASH_MODE_TORCH
                // "Automatic" needs the phone's own metering, which is off here.
                flash == FlashSetting.ON && isPhoto -> CameraMetadata.FLASH_MODE_SINGLE
                else -> CameraMetadata.FLASH_MODE_OFF
            }
        )
    }

    private fun applyWhiteBalance(b: CaptureRequest.Builder, p: CameraProfile) {
        val wanted = controls.whiteBalance
        val base = autoColor?.takeIf { it.cameraId == p.id }
        if (wanted is WhiteBalanceSetting.Kelvin && p.hasManualWhiteBalance && base?.transform != null) {
            val g = base.model.gains(wanted.value, base.gains)
            // Gains under 1 would turn blown highlights pink, so all are raised together.
            val lift = 1f / minOf(1f, g.red, g.blue)
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(g.red * lift, lift, lift, g.blue * lift))
            b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, base.transform)
            return
        }
        b.set(CaptureRequest.CONTROL_AWB_MODE, (wanted as? WhiteBalanceSetting.Preset)?.awbMode ?: CameraMetadata.CONTROL_AWB_MODE_AUTO)
        if (p.canLockWhiteBalance) b.set(CaptureRequest.CONTROL_AWB_LOCK, controls.lockWhiteBalance)
    }

    /** Remembers what automatic white balance chose, once it has settled. */
    private fun learnColor(s: ActiveSession, r: TotalCaptureResult) {
        if (r.get(CaptureResult.CONTROL_AWB_MODE) != CameraMetadata.CONTROL_AWB_MODE_AUTO) return
        val state = r.get(CaptureResult.CONTROL_AWB_STATE)
        if (state == CameraMetadata.CONTROL_AWB_STATE_SEARCHING || state == CameraMetadata.CONTROL_AWB_STATE_INACTIVE) return
        val g = r.get(CaptureResult.COLOR_CORRECTION_GAINS) ?: return
        val green = (g.greenEven + g.greenOdd) / 2
        if (green <= 0f || g.red <= 0f || g.blue <= 0f) return
        val id = s.key.cameraId
        val first = autoColor?.cameraId != id
        val model = autoColor?.takeIf { !first }?.model ?: WhiteBalance(s.request.profile.colorCalibration ?: ColorCalibration.GENERIC)
        autoColor = AutoColor(id, ColorGains(g.red / green, g.blue / green), r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM), model)
        // A manual setting that was waiting for this starting point can take effect now.
        if (first && controls.whiteBalance is WhiteBalanceSetting.Kelvin) updatePreview()
    }

    /** Returns the coordinate space that focus and metering areas must use at this zoom. */
    private fun applyZoom(b: CaptureRequest.Builder, p: CameraProfile): RectPx {
        val range = p.zoomRatioRange
        if (Build.VERSION.SDK_INT >= 30 && range != null) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, controls.zoom.coerceIn(range.min, range.max))
            // With a zoom ratio, areas are always relative to the whole visible picture.
            return RectPx(0, 0, p.activeArray.width, p.activeArray.height)
        }
        val crop = Geometry.zoomCrop(p.activeArray, controls.zoom.coerceIn(1f, maxOf(1f, p.maxDigitalZoom)))
        b.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(crop.left, crop.top, crop.right, crop.bottom))
        return crop
    }

    /** Sends a one-time command. The running preview keeps its settings, without the command. */
    private fun trigger(key: CaptureRequest.Key<Int>, value: Int, notify: CaptureSequencer?) {
        val s = active ?: return
        attempt("send a focus or metering command") {
            val request = previewRequest(s).apply { set(key, value) }.build()
            s.session.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    notify?.onTriggerProcessed()
                    onFrame(s, result)
                }
            }, handler)
        }
    }

    private val resetFocus = Runnable {
        if (focusPoint == null) return@Runnable
        if (sequencer != null || controls.lockFocus || controls.lockExposure) { scheduleFocusReset(); return@Runnable }
        focusPoint = null
        if (active?.request?.profile?.hasAutoFocus == true) {
            trigger(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, null)
        }
        updatePreview()
        _events.tryEmit(EngineEvent.FocusReset)
    }

    private fun scheduleFocusReset() {
        handler.removeCallbacks(resetFocus)
        handler.postDelayed(resetFocus, FOCUS_HOLD_MS)
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val s = active ?: return
            if (s.session === session) onFrame(s, result)
        }
    }

    private fun onFrame(s: ActiveSession, result: TotalCaptureResult) {
        if (active !== s) return
        failures = 0 // Frames are flowing, so any earlier trouble is over.
        val af = afPhase(result)
        lastAe = aePhase(result)
        // The UI does not need 30 updates a second, but a focus change should show at once.
        if (af != lastAf || frames++ % 8 == 0L) {
            learnColor(s, result)
            _live.value = LiveReading(
                iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                focus = af,
                activePhysicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
                focusDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE),
                kelvin = autoColor?.takeIf { it.cameraId == s.key.cameraId }?.let { it.model.estimateKelvin(it.gains) },
            )
        }
        lastAf = af
        sequencer?.let { perform(it, it.onResult(af, lastAe, SystemClock.elapsedRealtime())) }
    }

    private fun afPhase(r: CaptureResult) = when (r.get(CaptureResult.CONTROL_AF_STATE)) {
        CameraMetadata.CONTROL_AF_STATE_INACTIVE -> AfPhase.INACTIVE
        CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN, CameraMetadata.CONTROL_AF_STATE_ACTIVE_SCAN -> AfPhase.SCANNING
        CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED, CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED -> AfPhase.FOCUSED
        CameraMetadata.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> AfPhase.NOT_FOCUSED
        else -> AfPhase.UNKNOWN
    }

    private fun aePhase(r: CaptureResult) = when (r.get(CaptureResult.CONTROL_AE_STATE)) {
        CameraMetadata.CONTROL_AE_STATE_INACTIVE, CameraMetadata.CONTROL_AE_STATE_SEARCHING -> AePhase.SEARCHING
        CameraMetadata.CONTROL_AE_STATE_CONVERGED, CameraMetadata.CONTROL_AE_STATE_LOCKED -> AePhase.CONVERGED
        CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED -> AePhase.FLASH_REQUIRED
        CameraMetadata.CONTROL_AE_STATE_PRECAPTURE -> AePhase.PRECAPTURE
        else -> AePhase.UNKNOWN
    }

    // ---- Taking a photo ----------------------------------------------------------------------

    private fun beginShot(settings: ShotSettings) {
        val p = active?.request?.profile ?: return
        val flashWillFire = p.hasFlash && manualExposure(p) == null && (controls.flash == FlashSetting.ON ||
            (controls.flash == FlashSetting.AUTO && lastAe == AePhase.FLASH_REQUIRED))
        val next = CaptureSequencer(
            needsFocus = p.hasAutoFocus && controls.focusDiopters == null && !controls.lockFocus && (lastAf == AfPhase.SCANNING || lastAf == AfPhase.INACTIVE),
            needsPrecapture = flashWillFire,
        )
        sequencer = next
        sequencerShot = settings
        perform(next, next.start(SystemClock.elapsedRealtime()))
    }

    private fun perform(s: CaptureSequencer, step: CaptureStep) {
        when (step) {
            CaptureStep.WAIT -> Unit
            CaptureStep.TRIGGER_FOCUS -> {
                focusLockedForShot = true
                trigger(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START, s)
            }
            CaptureStep.TRIGGER_PRECAPTURE ->
                trigger(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START, s)
            CaptureStep.TAKE_PHOTO -> {
                val settings = sequencerShot
                sequencer = null; sequencerShot = null
                if (settings != null) expose(settings)
                if (focusLockedForShot && focusPoint == null) {
                    trigger(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, null)
                }
                focusLockedForShot = false
            }
        }
    }

    private fun expose(settings: ShotSettings) {
        val s = active ?: return
        val p = s.request.profile
        val now = System.currentTimeMillis()
        val shot = Shot(
            name = "PRO_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(now)),
            takenAtMs = now, settings = settings,
            rotation = Geometry.photoRotation(p.sensorOrientation, settings.deviceDegrees, p.facing),
            withRaw = s.raw != null,
        )
        shot.keepsJpeg = s.key.plan.format != PhotoFormat.RAW
        if (!shot.keepsJpeg) shot.filesLeft = 1
        shots += shot
        s.still.expect(); s.raw?.expect()
        val sent = attempt("take the photo") {
            val b = s.session.device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(s.still.reader.surface)
            s.raw?.let { b.addTarget(it.reader.surface) }
            applyControls(b, p, s.key.plan, isPhoto = true)
            b.set(CaptureRequest.JPEG_ORIENTATION, shot.rotation)
            b.set(CaptureRequest.JPEG_QUALITY, settings.jpegQuality.toByte())
            settings.location?.let { b.set(CaptureRequest.JPEG_GPS_LOCATION, it) }
            // Lets the phone use a frame from just before the press, which removes shutter lag.
            // Not in manual exposure, where earlier frames may have used the preview's shorter exposure.
            if (!shot.withRaw && manualExposure(p) == null && (controls.flash == FlashSetting.OFF || !p.hasFlash)) b.set(CaptureRequest.CONTROL_ENABLE_ZSL, true)
            s.session.capture(b.build(), photoCallback(s, shot), handler)
        }
        if (!sent) { s.still.done(); s.raw?.done(); fail(shot, "The camera did not accept the photo request."); return }
        handler.postDelayed({
            if (shot !in shots) return@postDelayed
            if (!shot.mainArrived) {
                s.still.done()
                fail(shot, "The camera took too long to deliver the photo.")
            } else if (shot.withRaw && !shot.rawArrived) {
                s.raw?.done()
                fail(shot, if (shot.keepsJpeg) "The photo was saved, but the camera did not deliver its RAW file." else "The camera did not deliver the RAW file.")
            }
        }, shotTimeoutMs())
    }

    private fun photoCallback(s: ActiveSession, shot: Shot) = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
            shot.timestamp = timestamp
            _events.tryEmit(EngineEvent.Exposed(exposureMs()))
        }

        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (shot.withRaw) s.pairer?.addMetadata(result.get(CaptureResult.SENSOR_TIMESTAMP) ?: shot.timestamp, result)
        }

        override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
            if (shot !in shots || shot.mainArrived) return
            s.still.done(); s.raw?.done()
            fail(shot, "The camera could not finish the photo.")
        }
    }

    private fun onStillImage(s: ActiveSession, reader: ImageReader) {
        val image = try { reader.acquireNextImage() } catch (e: IllegalStateException) { null } ?: return
        val timestamp = image.timestamp
        // JPEG and HEIC arrive as one finished file. Copying it frees the camera's buffer at once.
        val bytes = image.use { i -> i.planes[0].buffer.let { b -> ByteArray(b.remaining()).also(b::get) } }
        val waiting = shots.filter { !it.mainArrived }
        val shot = waiting.firstOrNull { it.timestamp == timestamp } ?: waiting.firstOrNull() ?: return
        shot.mainArrived = true
        s.still.done()
        if (!shot.keepsJpeg) { takeQueuedShot(); return }
        val heic = s.key.plan.format == PhotoFormat.HEIF
        saveInBackground(shot, isMain = true, cleanup = {}) {
            store.save(
                shot.name + if (heic) ".heic" else ".jpg",
                if (heic) PhotoStore.MIME_HEIC else PhotoStore.MIME_JPEG, shot.takenAtMs,
            ) { it.write(bytes) }
        }
        takeQueuedShot()
    }

    private fun onRawImage(s: ActiveSession, reader: ImageReader) {
        val image = try { reader.acquireNextImage() } catch (e: IllegalStateException) { null } ?: return
        val pairer = s.pairer
        if (pairer != null) pairer.addImage(image.timestamp, image) else image.close()
    }

    private fun pairerFor(raw: HeldReader, cameraId: String) = FramePairer<Image, TotalCaptureResult>(
        capacity = MAX_IN_FLIGHT,
        release = { it.close(); raw.done() },
        onPair = { image, result ->
            val shot = shots.firstOrNull { it.withRaw && it.timestamp == image.timestamp }
            if (shot == null) { image.close(); raw.done() }
            else {
                shot.rawArrived = true
                saveInBackground(shot, isMain = !shot.keepsJpeg, cleanup = { image.close(); raw.done() }) {
                    store.save(shot.name + ".dng", PhotoStore.MIME_DNG, shot.takenAtMs) { out ->
                        dngWriter.write(out, image, result, cameraId, shot.rotation, shot.settings.location)
                    }
                }
            }
        },
    )

    private fun saveInBackground(shot: Shot, isMain: Boolean, cleanup: () -> Unit, save: () -> Uri) {
        diskIo.execute {
            val saved = try { Result.success(save()) } catch (e: Exception) { Result.failure(e) }
            cleanup()
            handler.post {
                shot.filesLeft--
                saved.onSuccess { if (isMain) shot.uri = it }.onFailure {
                    Log.e(TAG, "Could not save ${shot.name}", it)
                    _events.tryEmit(EngineEvent.ShotFailed(if (isMain) "The photo could not be saved." else "The RAW file could not be saved."))
                }
                if (isMain) shot.uri?.let { _events.tryEmit(EngineEvent.Saved(it, shot.withRaw)) }
                if (shot.filesLeft == 0) { shots -= shot; takeQueuedShot() }
            }
        }
    }

    private fun fail(shot: Shot, message: String) {
        shots -= shot
        _events.tryEmit(EngineEvent.ShotFailed(message))
        takeQueuedShot()
    }

    /** RAW images keep their buffer until written to disk, so those shots count for longer. */
    private fun hasRoom() = sequencer == null &&
        shots.count { !it.mainArrived } < MAX_IN_FLIGHT && shots.count { it.withRaw } < MAX_IN_FLIGHT

    private fun takeQueuedShot() {
        val next = queuedShot ?: return
        if (active == null || !hasRoom()) return
        queuedShot = null
        beginShot(next)
    }

    // ---- Small helpers -----------------------------------------------------------------------

    private fun onCameraThread(block: () -> Unit) { handler.post(block) }

    /** The camera can disappear between any two calls. The device callback then does the recovery. */
    private inline fun attempt(what: String, block: () -> Unit): Boolean = try { block(); true } catch (e: Exception) {
        Log.w(TAG, "Could not $what", e)
        false
    }

    private fun StreamPlan.withoutRaw() = if (rawSize == null) this else copy(format = PhotoFormat.JPEG, rawSize = null)

    private companion object {
        const val TAG = "CameraEngine"
        const val MAX_IN_FLIGHT = 2
        const val FOCUS_HOLD_MS = 5_000L
        const val SHOT_TIMEOUT_MS = 12_000L
        const val CLOSE_LIMIT_MS = 1_500L
        const val AVAILABILITY_POLL_MS = 2_000L
    }
}
