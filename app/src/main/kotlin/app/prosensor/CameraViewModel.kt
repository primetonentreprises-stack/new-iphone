package app.prosensor

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaActionSound
import android.net.Uri
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.prosensor.camera.CameraEngine
import app.prosensor.camera.Controls
import app.prosensor.camera.DeviceProber
import app.prosensor.camera.EngineEvent
import app.prosensor.camera.EngineState
import app.prosensor.camera.FlashSetting
import app.prosensor.camera.LiveReading
import app.prosensor.camera.PhotoStore
import app.prosensor.camera.SessionRequest
import app.prosensor.camera.ShotSettings
import app.prosensor.camera.WhiteBalanceSetting
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.CapabilityEngine
import app.prosensor.core.capability.CapabilityReport
import app.prosensor.core.capability.Facing
import app.prosensor.core.capture.AfPhase
import app.prosensor.core.capture.StorageRules
import app.prosensor.core.manual.ExposureScale
import app.prosensor.core.manual.KelvinScale
import app.prosensor.core.stream.AspectRatio
import app.prosensor.core.stream.PhotoFormat
import app.prosensor.core.stream.StreamPlan
import app.prosensor.core.stream.StreamPlanner
import app.prosensor.core.zoom.ZoomPlanner
import app.prosensor.core.zoom.ZoomReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class Screen { CAMERA, SETTINGS, CAPABILITIES }

data class FocusTarget(val u: Float, val v: Float)

data class CameraUiState(
    val screen: Screen = Screen.CAMERA,
    val report: CapabilityReport? = null,
    val settings: Settings = Settings(),
    /** The camera in use now. A lens change can replace it. */
    val profile: CameraProfile? = null,
    val plan: StreamPlan? = null,
    val engine: EngineState = EngineState.Idle,
    val facing: Facing = Facing.BACK,
    val canSwitchFacing: Boolean = false,
    val zoom: Float = 1f,
    val zoomStops: List<Float> = emptyList(),
    val aspects: List<AspectRatio> = emptyList(),
    val formats: Set<PhotoFormat> = setOf(PhotoFormat.JPEG),
    val flash: FlashSetting = FlashSetting.OFF,
    val timerSeconds: Int = 0,
    val countdown: Int? = null,
    val focus: FocusTarget? = null,
    /** Exposure compensation in EV, within [evLimit] either way. */
    val ev: Float = 0f,
    val evLimit: Float = 0f,
    val notice: String? = null,
    val lastPhoto: Uri? = null,
    val thumbnail: Bitmap? = null,
    /** Goes up by one per exposure, which drives the brief viewfinder blink. */
    val exposures: Int = 0,
    val mode: CameraMode = CameraMode.PHOTO,
    val pro: ProSettings = ProSettings(),
    val lockExposure: Boolean = false,
    val lockFocus: Boolean = false,
    val lockWhiteBalance: Boolean = false,
    /** Length of a long exposure in progress, or null. */
    val exposingMs: Long? = null,
)

class CameraViewModel(private val app: Application) : AndroidViewModel(app) {
    private val store = PhotoStore(app)
    private val engine = CameraEngine(app, store)
    private val settingsStore = SettingsStore(app)
    private val orientation = PhoneOrientation(app)
    private val location = LocationTagger(app)
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }

    private val _ui = MutableStateFlow(CameraUiState(settings = settingsStore.load()))
    val ui: StateFlow<CameraUiState> = _ui.asStateFlow()
    val deviceDegrees: StateFlow<Int> = orientation.degrees
    val tilt: StateFlow<Float?> = orientation.tilt
    val live: StateFlow<LiveReading> = engine.live
    val focusPhase: StateFlow<AfPhase> = engine.live.map { it.focus }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), AfPhase.UNKNOWN)
    val zoomReading: StateFlow<ZoomReading?> = combine(_ui, engine.live) { ui, live -> planner?.read(ui.zoom, live.activePhysicalId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), null)

    private var planner: ZoomPlanner? = null
    private var inForeground = false
    private var hasPermission = false
    private var probing = false
    private var countdownJob: Job? = null
    private var noticeJob: Job? = null
    private var lockJob: Job? = null

    init {
        viewModelScope.launch { engine.state.collect { s -> _ui.update { it.copy(engine = s) } } }
        viewModelScope.launch { engine.events.collect(::onEvent) }
    }

    // ---- Lifecycle ---------------------------------------------------------------------------

    fun onForeground(cameraAllowed: Boolean) { inForeground = true; hasPermission = cameraAllowed; refresh() }

    fun onBackground() { inForeground = false; cancelCountdown(); refresh() }

    fun show(screen: Screen) { cancelCountdown(); _ui.update { it.copy(screen = screen) }; refresh() }

    /** Also the "Try again" button. */
    fun refresh() {
        val run = inForeground && hasPermission && _ui.value.screen == Screen.CAMERA
        if (!run) {
            engine.stop(); orientation.stop(); location.stop()
            lockJob?.cancel()
            _ui.update { it.unlocked().copy(focus = null, exposingMs = null) }
            return
        }
        orientation.start()
        if (_ui.value.settings.location) location.start() else location.stop()
        if (_ui.value.report == null) probe() else configure()
        refreshThumbnail(null)
    }

    /** Runs once per app start: it takes a moment, and a system update can change the answers. */
    private fun probe() {
        if (probing) return
        probing = true
        viewModelScope.launch {
            val report = withContext(Dispatchers.Default) { CapabilityEngine.assess(DeviceProber(app).probe()) }
            probing = false
            val back = report.device.primary(Facing.BACK) != null
            val front = report.device.primary(Facing.FRONT) != null
            _ui.update { it.copy(report = report, canSwitchFacing = back && front, facing = if (back) Facing.BACK else Facing.FRONT) }
            if (back || front) useFacing(_ui.value.facing)
        }
    }

    // ---- Configuration -----------------------------------------------------------------------

    private fun useFacing(facing: Facing) {
        val device = _ui.value.report?.device ?: return
        planner = ZoomPlanner(device, facing)
        val main = device.primary(facing)
        _ui.update {
            it.copy(
                facing = facing, zoom = 1f, zoomStops = planner?.stops.orEmpty(), ev = 0f, focus = null,
                formats = main?.let(StreamPlanner::formats) ?: setOf(PhotoFormat.JPEG),
            )
        }
        configure()
    }

    /** Works out camera and streams from the current choices. The engine restarts only what changed. */
    private fun configure() {
        if (!inForeground || !hasPermission || _ui.value.screen != Screen.CAMERA) return
        val s = _ui.value
        val route = planner?.route(s.zoom, s.profile?.id) ?: return
        val profile = s.report?.device?.camera(route.cameraId) ?: return
        val aspects = StreamPlanner.aspects(profile)
        val plan = StreamPlanner.plan(profile, s.settings.aspect.takeIf { it in aspects } ?: aspects.first(), s.settings.format) ?: return
        val sameCamera = profile.id == s.profile?.id
        // Another camera has other limits, so taken-over values start again from automatic.
        if (!sameCamera) { lockJob?.cancel(); _ui.update { it.unlocked().copy(pro = ProSettings()) } }
        _ui.update {
            it.copy(
                profile = profile, plan = plan, aspects = aspects, focus = if (sameCamera) it.focus else null,
                evLimit = minOf(MAX_EV, profile.evIndexRange.max * profile.evStep, -profile.evIndexRange.min * profile.evStep).coerceAtLeast(0f),
                flash = if (profile.hasFlash) it.flash else FlashSetting.OFF,
            )
        }
        engine.start(SessionRequest(profile, plan))
        sendControls()
    }

    private fun sendControls() {
        val s = _ui.value
        val profile = s.profile ?: return
        val route = planner?.route(s.zoom, profile.id) ?: return
        val pro = if (s.mode == CameraMode.PRO) s.pro else ProSettings()
        engine.setControls(
            Controls(
                zoom = route.cameraZoom,
                evIndex = if (profile.evStep > 0f) (s.ev / profile.evStep).roundToInt() else 0,
                flash = s.flash,
                exposure = pro.exposure,
                focusDiopters = pro.focusStep?.let { ProDials.focusScale(profile).diopters(it) },
                whiteBalance = when {
                    pro.kelvin != null -> WhiteBalanceSetting.Kelvin(pro.kelvin)
                    pro.whiteBalanceMode != null -> WhiteBalanceSetting.Preset(pro.whiteBalanceMode)
                    else -> WhiteBalanceSetting.Auto
                },
                lockExposure = s.lockExposure, lockFocus = s.lockFocus, lockWhiteBalance = s.lockWhiteBalance,
            )
        )
    }

    // ---- What the photographer does ----------------------------------------------------------

    fun onSurface(surface: Surface, width: Int, height: Int) = engine.setSurface(surface, width, height)
    fun onSurfaceGone(surface: Surface) = engine.clearSurface(surface)

    fun zoomTo(value: Float) {
        val p = planner ?: return
        val z = value.coerceIn(p.range.start, p.range.endInclusive)
        _ui.update { it.copy(zoom = z) }
        if (p.route(z, _ui.value.profile?.id)?.cameraId != _ui.value.profile?.id) configure() else sendControls()
    }

    fun zoomBy(factor: Float) = zoomTo(_ui.value.zoom * factor)

    fun focusAt(u: Float, v: Float, displayDegrees: Int) {
        val p = _ui.value.profile ?: return
        if (p.maxAfRegions == 0 && p.maxAeRegions == 0) return // The marker would promise something the lens cannot do.
        val pro = _ui.value.pro
        if (_ui.value.mode == CameraMode.PRO && pro.exposure != null && pro.focusStep != null) return // Both are in the photographer's hands.
        lockJob?.cancel()
        _ui.update { it.copy(focus = FocusTarget(u, v), ev = 0f, lockExposure = false, lockFocus = false) }
        sendControls()
        engine.focusAt(u, v, displayDegrees)
    }

    /** Press and hold: focus and expose here, then keep both until the next tap. */
    fun lockAt(u: Float, v: Float, displayDegrees: Int) {
        focusAt(u, v, displayDegrees)
        if (_ui.value.focus == null) return
        lockJob = viewModelScope.launch {
            delay(1_200) // Time for focus and exposure to settle on the new spot.
            _ui.update { it.copy(lockExposure = it.profile?.canLockExposure == true, lockFocus = it.profile?.hasAutoFocus == true) }
            sendControls()
        }
    }

    // ---- Pro mode ----------------------------------------------------------------------------

    fun setMode(mode: CameraMode) {
        if (mode == _ui.value.mode) return
        lockJob?.cancel()
        _ui.update { it.unlocked().copy(mode = mode, focus = null, ev = 0f, pro = it.pro.copy(open = null)) }
        sendControls()
    }

    fun stepMode(by: Int) = CameraMode.entries.getOrNull(_ui.value.mode.ordinal + by)?.let(::setMode)

    fun openDial(d: Dial, unavailable: Int?) {
        if (unavailable != null) { notify(app.getString(unavailable)); return }
        _ui.update { it.copy(pro = it.pro.copy(open = if (it.pro.open == d) null else d)) }
    }

    fun dialTo(d: Dial, index: Int) {
        val p = _ui.value.profile ?: return
        val reading = engine.live.value
        _ui.update { s ->
            val pro = s.pro
            when (d) {
                Dial.ISO, Dial.SHUTTER -> {
                    if (!p.hasManualExposure) return
                    val from = pro.exposure ?: ProDials.startingExposure(p, reading)
                    val next = if (d == Dial.ISO) from.copy(iso = ExposureScale.isos(p.isoRange!!).getOrNull(index) ?: return)
                        else from.copy(timeNs = ExposureScale.times(p.exposureTimeRangeNs!!).getOrNull(index) ?: return)
                    // Automatic flash and exposure compensation both rely on the phone's metering.
                    s.copy(pro = pro.copy(exposure = next), lockExposure = false, ev = 0f, flash = if (s.flash == FlashSetting.AUTO) FlashSetting.OFF else s.flash)
                }
                Dial.EV -> s.copy(ev = ProDials.evAt(index, p, s.evLimit).coerceIn(-s.evLimit, s.evLimit))
                Dial.FOCUS -> s.copy(pro = pro.copy(focusStep = index), lockFocus = false, focus = null)
                Dial.WHITE_BALANCE ->
                    if (p.hasManualWhiteBalance) s.copy(pro = pro.copy(kelvin = KelvinScale.VALUES.getOrNull(index)), lockWhiteBalance = false)
                    else s.copy(pro = pro.copy(whiteBalanceMode = ProDials.presets(p).getOrNull(index)?.first), lockWhiteBalance = false)
            }
        }
        sendControls()
    }

    fun dialAuto(d: Dial) {
        _ui.update { s ->
            when (d) {
                Dial.ISO, Dial.SHUTTER -> s.copy(pro = s.pro.copy(exposure = null), lockExposure = false)
                Dial.EV -> s.copy(ev = 0f)
                Dial.FOCUS -> s.copy(pro = s.pro.copy(focusStep = null), lockFocus = false)
                Dial.WHITE_BALANCE -> s.copy(pro = s.pro.copy(kelvin = null, whiteBalanceMode = null), lockWhiteBalance = false)
            }
        }
        sendControls()
    }

    /** Holds what automatic has chosen. A manual value goes back to automatic first. */
    fun toggleLock(d: Dial) {
        lockJob?.cancel()
        _ui.update { s ->
            when (d) {
                Dial.ISO, Dial.SHUTTER -> s.copy(lockExposure = !s.lockExposure, pro = s.pro.copy(exposure = null))
                Dial.FOCUS -> s.copy(lockFocus = !s.lockFocus, pro = s.pro.copy(focusStep = null))
                Dial.WHITE_BALANCE -> s.copy(lockWhiteBalance = !s.lockWhiteBalance, pro = s.pro.copy(kelvin = null, whiteBalanceMode = null))
                Dial.EV -> s
            }
        }
        sendControls()
    }

    private fun CameraUiState.unlocked() = copy(lockExposure = false, lockFocus = false, lockWhiteBalance = false)

    fun nextFormat() {
        val offered = PhotoFormat.entries.filter { it in _ui.value.formats }
        val at = offered.indexOf(_ui.value.settings.format)
        change { it.copy(format = offered[(at + 1) % offered.size]) }
        configure()
    }

    // ---- Everyday controls -------------------------------------------------------------------

    fun setEv(ev: Float) {
        _ui.update { it.copy(ev = ev.coerceIn(-it.evLimit, it.evLimit)) }
        sendControls()
    }

    fun nextFlash() {
        _ui.update {
            val manual = it.mode == CameraMode.PRO && it.pro.exposure != null
            val choices = FlashSetting.entries.filter { f -> !(manual && f == FlashSetting.AUTO) }
            it.copy(flash = choices[(choices.indexOf(it.flash) + 1) % choices.size])
        }
        sendControls()
    }

    fun nextTimer() = _ui.update { it.copy(timerSeconds = when (it.timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }) }

    fun nextAspect() {
        val s = _ui.value
        if (s.aspects.size < 2) return
        val current = s.aspects.indexOf(s.settings.aspect).coerceAtLeast(0)
        change { it.copy(aspect = s.aspects[(current + 1) % s.aspects.size]) }
        configure()
    }

    fun switchFacing() {
        if (_ui.value.canSwitchFacing) useFacing(if (_ui.value.facing == Facing.BACK) Facing.FRONT else Facing.BACK)
    }

    /** Settings take effect when the camera screen opens again. */
    fun change(edit: (Settings) -> Settings) {
        _ui.update { it.copy(settings = edit(it.settings)) }
        settingsStore.save(_ui.value.settings)
    }

    fun shutter() {
        val s = _ui.value
        if (s.screen != Screen.CAMERA || s.engine !is EngineState.Running) return
        if (countdownJob?.isActive == true) { cancelCountdown(); return }
        if (s.timerSeconds == 0) { takePhoto(); return }
        countdownJob = viewModelScope.launch {
            for (left in s.timerSeconds downTo 1) { _ui.update { it.copy(countdown = left) }; delay(1_000) }
            _ui.update { it.copy(countdown = null) }
            takePhoto()
        }
    }

    private fun takePhoto() {
        val s = _ui.value
        val plan = s.plan ?: return
        if (StorageRules.shotsLeft(store.freeBytes(), StorageRules.estimateBytes(plan, s.settings.quality)) == 0L) {
            notify(app.getString(R.string.storage_full))
            return
        }
        engine.takePhoto(ShotSettings(orientation.degrees.value, s.settings.quality, if (s.settings.location) location.current() else null))
    }

    private fun cancelCountdown() { countdownJob?.cancel(); countdownJob = null; _ui.update { it.copy(countdown = null) } }

    // ---- News from the engine ----------------------------------------------------------------

    private fun onEvent(e: EngineEvent) {
        when (e) {
            is EngineEvent.Exposed -> {
                val isLong = _ui.value.mode == CameraMode.PRO && _ui.value.pro.exposure != null && e.exposureMs >= 400
                _ui.update { it.copy(exposures = it.exposures + 1, exposingMs = if (isLong) e.exposureMs else null) }
                if (_ui.value.settings.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
            }
            is EngineEvent.Saved -> { _ui.update { it.copy(exposingMs = null) }; refreshThumbnail(e.uri) }
            is EngineEvent.ShotFailed -> { _ui.update { it.copy(exposingMs = null) }; notify(e.message) }
            is EngineEvent.Notice -> notify(e.message)
            EngineEvent.FocusReset -> { _ui.update { it.copy(focus = null, ev = 0f) }; sendControls() }
        }
    }

    fun notify(message: String) {
        noticeJob?.cancel()
        _ui.update { it.copy(notice = message) }
        noticeJob = viewModelScope.launch { delay(4_000); _ui.update { it.copy(notice = null) } }
    }

    private fun refreshThumbnail(known: Uri?) {
        viewModelScope.launch {
            val (uri, bitmap) = withContext(Dispatchers.IO) {
                val u = known ?: store.latest(includeRaw = _ui.value.settings.format == PhotoFormat.RAW)
                u to u?.let { store.thumbnail(it, THUMBNAIL_PX) }
            }
            _ui.update { it.copy(lastPhoto = uri, thumbnail = bitmap) }
        }
    }

    override fun onCleared() {
        orientation.stop(); location.stop(); engine.release(); sound.release()
    }

    private companion object {
        const val MAX_EV = 3f
        const val THUMBNAIL_PX = 192
    }
}
