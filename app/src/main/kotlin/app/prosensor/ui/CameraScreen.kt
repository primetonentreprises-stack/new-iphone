package app.prosensor.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.prosensor.CameraMode
import app.prosensor.CameraUiState
import app.prosensor.CameraViewModel
import app.prosensor.R
import app.prosensor.Screen
import app.prosensor.camera.EngineState
import app.prosensor.camera.FlashSetting
import app.prosensor.core.capability.CapabilityEngine
import app.prosensor.core.stream.PhotoFormat
import app.prosensor.core.zoom.ZoomKind
import app.prosensor.core.zoom.ZoomReading
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

@Composable
fun CameraScreen(ui: CameraUiState, vm: CameraViewModel) {
    val deviceDegrees by vm.deviceDegrees.collectAsStateWithLifecycle()
    val iconTurn = shortestTurn(-deviceDegrees)

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        TopBar(ui, vm, iconTurn)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                ui.report != null && ui.report.device.primary(ui.facing) == null -> Message(stringResource(R.string.no_camera), null)
                ui.engine is EngineState.Failed -> Message(ui.engine.message, vm::refresh)
                else -> Viewfinder(ui, vm, deviceDegrees)
            }
            if (ui.engine == EngineState.Interrupted) Message(stringResource(R.string.interrupted), null)
            ui.countdown?.let {
                Text(
                    "$it", color = Color.White, fontSize = 112.sp, fontWeight = FontWeight.Light,
                    modifier = Modifier.graphicsLayer { rotationZ = iconTurn }.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Notice(ui.notice)
                if (ui.exposingMs != null) Hint(stringResource(R.string.keep_still))
                if (ui.mode == CameraMode.PRO && ui.pro.open != null) OpenDial(ui, vm)
                else if (ui.zoomStops.isNotEmpty()) ZoomBar(ui, vm)
            }
        }
        if (ui.mode == CameraMode.PRO) ProTiles(ui, vm)
        BottomBar(ui, vm, iconTurn)
        ModeSelector(ui, vm)
    }
}

/** Turns icons with the phone, always the short way round. */
@Composable
private fun shortestTurn(target: Int): Float {
    var goal by remember { mutableStateOf(target.toFloat()) }
    LaunchedEffect(target) { goal += ((target - goal) % 360 + 540) % 360 - 180 }
    val turn by animateFloatAsState(goal, tween(220), label = "icons")
    return turn
}

@Composable
private fun TopBar(ui: CameraUiState, vm: CameraViewModel, turn: Float) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(56.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIcon(R.drawable.ic_settings, stringResource(R.string.settings), false, turn) { vm.show(Screen.SETTINGS) }
        if (ui.profile?.hasFlash == true) {
            val (icon, label) = when (ui.flash) {
                FlashSetting.OFF -> R.drawable.ic_flash_off to R.string.flash_off
                FlashSetting.AUTO -> R.drawable.ic_flash_auto to R.string.flash_auto
                FlashSetting.ON -> R.drawable.ic_flash_on to R.string.flash_on
                FlashSetting.TORCH -> R.drawable.ic_torch to R.string.flash_torch
            }
            BarIcon(icon, stringResource(label), ui.flash != FlashSetting.OFF, turn, vm::nextFlash)
        }
        val timerLabel = if (ui.timerSeconds == 0) stringResource(R.string.timer_off) else stringResource(R.string.timer_seconds, ui.timerSeconds)
        if (ui.timerSeconds == 0) BarIcon(R.drawable.ic_timer, timerLabel, false, turn, vm::nextTimer)
        else BarText("${ui.timerSeconds}s", timerLabel, true, turn, vm::nextTimer)

        val plan = ui.plan
        if (plan != null) {
            val shape = ui.settings.aspect.takeIf { it in ui.aspects } ?: ui.aspects.first()
            if (ui.aspects.size > 1) BarText(shape.label, stringResource(R.string.aspect, shape.label), false, turn, vm::nextAspect)
            // Shows what will really be saved, not what was asked for.
            val saved = (ui.engine as? EngineState.Running)?.plan ?: plan
            val mp = saved.stillSize.megapixels.roundToInt()
            if (ui.mode == CameraMode.PRO && ui.formats.size > 1) {
                val name = stringResource(
                    when (saved.format) {
                        PhotoFormat.JPEG -> R.string.short_jpeg; PhotoFormat.HEIF -> R.string.short_heif
                        PhotoFormat.RAW_JPEG -> R.string.short_raw_jpeg; PhotoFormat.RAW -> R.string.short_raw
                    }
                )
                Box(
                    Modifier.height(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = vm::nextFormat).padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(name, color = if (saved.rawSize != null) Accent else Color.White, style = Figures, maxLines = 1) }
            } else Text(
                stringResource(
                    when (saved.format) { PhotoFormat.RAW_JPEG -> R.string.resolution_raw; PhotoFormat.RAW -> R.string.resolution_raw_only; else -> R.string.resolution },
                    mp,
                ),
                color = Quiet, style = Figures, modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun BarIcon(icon: Int, label: String, active: Boolean, turn: Float, onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(painterResource(icon), label, Modifier.graphicsLayer { rotationZ = turn }, tint = if (active) Accent else Color.White)
    }
}

@Composable
private fun BarText(text: String, label: String, active: Boolean, turn: Float, onClick: () -> Unit) {
    IconButton(onClick) {
        Text(
            text, color = if (active) Accent else Color.White, style = Figures, maxLines = 1,
            modifier = Modifier.graphicsLayer { rotationZ = turn }.semantics { contentDescription = label },
        )
    }
}

/** Tap a number to jump to that zoom, or drag along the bar for anything in between. */
@Composable
private fun ZoomBar(ui: CameraUiState, vm: CameraViewModel) {
    val reading by vm.zoomReading.collectAsStateWithLifecycle()
    val selected = ui.zoomStops.lastOrNull { ui.zoom >= it * 0.99f } ?: ui.zoomStops.first()
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        reading?.takeIf { abs(ui.zoom - 1f) > 0.02f }?.let { ZoomKindLabel(it) }
        Row(
            Modifier.clip(CircleShape).background(Scrim).padding(4.dp).pointerInput(Unit) {
                detectHorizontalDragGestures { change, dx -> change.consume(); vm.zoomBy(exp(dx / (220 * density))) }
            },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ui.zoomStops.forEach { stop ->
                val on = stop == selected
                val text = CapabilityEngine.zoomLabel(if (on) ui.zoom else stop)
                val label = stringResource(R.string.zoom_to, text)
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(if (on) Color(0x59000000) else Color.Transparent)
                        .clickable(role = Role.Button) { vm.zoomTo(stop) }.semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) { Text(text, color = if (on) Accent else Color.White, style = Figures, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun ZoomKindLabel(r: ZoomReading) {
    val text = when (r.kind) {
        ZoomKind.OPTICAL -> stringResource(R.string.zoom_optical)
        ZoomKind.SENSOR_CROP -> stringResource(R.string.zoom_sensor_crop)
        ZoomKind.DIGITAL -> stringResource(R.string.zoom_digital, CapabilityEngine.zoomLabel(r.crop))
    }
    Text(
        text, color = Color.White, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.clip(CircleShape).background(Scrim).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun BottomBar(ui: CameraUiState, vm: CameraViewModel, turn: Float) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        LastPhoto(ui, vm, turn)
        ShutterButton(ready = ui.engine is EngineState.Running, counting = ui.countdown != null, exposingMs = ui.exposingMs, onClick = vm::shutter)
        if (ui.canSwitchFacing) {
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(Panel).clickable(role = Role.Button, onClick = vm::switchFacing),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_switch), stringResource(R.string.switch_camera), Modifier.graphicsLayer { rotationZ = turn }, tint = Color.White) }
        } else Spacer(Modifier.size(52.dp))
    }
}

@Composable
private fun LastPhoto(ui: CameraUiState, vm: CameraViewModel, turn: Float) {
    val context = LocalContext.current
    val noViewer = stringResource(R.string.no_viewer)
    val label = stringResource(R.string.last_photo)
    val uri = ui.lastPhoto
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.size(52.dp).clip(shape).background(Panel)) {
        if (uri != null && ui.thumbnail != null) {
            val image = remember(ui.thumbnail) { ui.thumbnail.asImageBitmap() }
            Image(
                image, label, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = turn }.clickable(role = Role.Button) {
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try { context.startActivity(view) } catch (e: ActivityNotFoundException) { vm.notify(noViewer) }
                },
            )
        }
    }
}

@Composable
private fun ShutterButton(ready: Boolean, counting: Boolean, exposingMs: Long?, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, tween(90), label = "shutter")
    val fade by animateFloatAsState(if (ready) 1f else 0.4f, label = "ready")
    val exposed = remember { Animatable(0f) }
    LaunchedEffect(exposingMs) {
        exposed.snapTo(0f)
        if (exposingMs != null) exposed.animateTo(1f, tween(exposingMs.toInt(), easing = LinearEasing))
    }
    val label = stringResource(if (counting) R.string.cancel_timer else R.string.shutter)
    Box(
        Modifier.size(80.dp).graphicsLayer { alpha = fade }.border(3.dp, Color.White, CircleShape)
            .clickable(touch, indication = null, enabled = ready, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (exposingMs != null) {
            Canvas(Modifier.fillMaxSize()) {
                val line = 5.dp.toPx()
                drawArc(
                    Accent, -90f, 360f * exposed.value, false, Offset(line / 2, line / 2),
                    Size(size.width - line, size.height - line), style = Stroke(line, cap = StrokeCap.Round),
                )
            }
        }
        Box(
            Modifier.size(if (counting) 30.dp else 66.dp).graphicsLayer { scaleX = scale; scaleY = scale }
                .background(if (counting) Accent else Color.White, if (counting) RoundedCornerShape(6.dp) else CircleShape)
        )
    }
}

@Composable
private fun Notice(text: String?) {
    // Keeps the words in place while the message fades out.
    var last by remember { mutableStateOf("") }
    LaunchedEffect(text) { if (text != null) last = text }
    AnimatedVisibility(visible = text != null, enter = fadeIn(), exit = fadeOut()) {
        Text(
            text ?: last, color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE0101012))
                .padding(horizontal = 16.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun Hint(text: String) = Text(
    text, color = Color.White, style = MaterialTheme.typography.labelMedium,
    modifier = Modifier.clip(CircleShape).background(Scrim).padding(horizontal = 12.dp, vertical = 5.dp),
)

@Composable
private fun Message(text: String, retry: (() -> Unit)?) {
    Column(
        Modifier.padding(32.dp).widthIn(max = 420.dp).heightIn(min = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Text(text, color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (retry != null) Button(retry) { Text(stringResource(R.string.try_again)) }
    }
}

/** A short dark blink that confirms the moment of exposure. */
@Composable
fun ExposureBlink(exposures: Int, modifier: Modifier) {
    val dark = remember { Animatable(0f) }
    // Photos taken before this screen appeared must not blink again.
    val seen = remember { exposures }
    LaunchedEffect(exposures) {
        if (exposures != seen) { dark.snapTo(0.75f); dark.animateTo(0f, tween(160)) }
    }
    Box(modifier.graphicsLayer { alpha = dark.value }.background(Color.Black))
}
