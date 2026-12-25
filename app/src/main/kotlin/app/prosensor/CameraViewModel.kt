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
import app.prosensor.camera.PhotoStore
import app.prosensor.camera.SessionRequest
import app.prosensor.camera.ShotSettings
import app.prosensor.core.capability.CameraProfile
import app.prosensor.core.capability.CapabilityEngine
import app.prosensor.core.capability.CapabilityReport
import app.prosensor.core.capability.Facing
import app.prosensor.core.capture.AfPhase
import app.prosensor.core.capture.StorageRules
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
    val focusPhase: StateFlow<AfPhase> = engine.live.map { it.focus }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), AfPhase.UNKNOWN)
    val zoomReading: StateFlow<ZoomReading?> = combine(_ui, engine.live) { ui, live -> planner?.read(ui.zoom, live.activePhysicalId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), null)

    private var planner: ZoomPlanner? = null
    private var inForeground = false
    private var hasPermission = false
    private var probing = false
    private var countdownJob: Job? = null
    private var noticeJob: Job? = null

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
        if (!run) { engine.stop(); orientation.stop(); location.stop(); _ui.update { it.copy(focus = null) }; return }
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
        _ui.update {
            it.copy(
                profile = profile, plan = plan, aspects = aspects, focus = if (profile.id == s.profile?.id) it.focus else null,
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
        engine.setControls(Controls(route.cameraZoom, if (profile.evStep > 0f) (s.ev / profile.evStep).roundToInt() else 0, s.flash))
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
        _ui.update { it.copy(focus = FocusTarget(u, v), ev = 0f) }
        sendControls()
        engine.focusAt(u, v, displayDegrees)
    }

    fun setEv(ev: Float) {
        _ui.update { it.copy(ev = ev.coerceIn(-it.evLimit, it.evLimit)) }
        sendControls()
    }

    fun nextFlash() {
        _ui.update { it.copy(flash = FlashSetting.entries[(it.flash.ordinal + 1) % FlashSetting.entries.size]) }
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
            EngineEvent.Exposed -> {
                _ui.update { it.copy(exposures = it.exposures + 1) }
                if (_ui.value.settings.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
            }
            is EngineEvent.Saved -> refreshThumbnail(e.uri)
            is EngineEvent.ShotFailed -> notify(e.message)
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
                val u = known ?: store.latest()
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
