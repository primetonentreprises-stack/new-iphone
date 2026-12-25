package app.prosensor.ui

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.prosensor.CameraUiState
import app.prosensor.CameraViewModel
import app.prosensor.FocusTarget
import app.prosensor.R
import app.prosensor.camera.EngineState
import app.prosensor.core.capture.AfPhase
import app.prosensor.core.geometry.Geometry
import kotlin.math.abs

@Composable
fun Viewfinder(ui: CameraUiState, vm: CameraViewModel, deviceDegrees: Int) {
    val plan = ui.plan ?: return
    val profile = ui.profile ?: return
    val displayDegrees = displayDegrees()
    val sideways = Geometry.previewRotation(profile.sensorOrientation, displayDegrees, profile.facing) % 180 != 0
    val size = plan.previewSize
    val ratio = if (sideways) size.height.toFloat() / size.width else size.width.toFloat() / size.height
    val running = ui.engine is EngineState.Running
    val veil by animateFloatAsState(if (running) 0f else 1f, tween(if (running) 220 else 60), label = "veil")
    val turnNow by rememberUpdatedState(displayDegrees)

    Box(
        Modifier.aspectRatio(ratio)
            .pointerInput(Unit) { detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) vm.zoomBy(zoom) } }
            .pointerInput(Unit) {
                detectTapGestures { p -> vm.focusAt(p.x / this.size.width, p.y / this.size.height, turnNow) }
            }
    ) {
        // A SurfaceView goes straight to the display hardware, which saves battery and delay.
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) = Unit
                        override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = vm.onSurface(h.surface, width, height)
                        override fun surfaceDestroyed(h: SurfaceHolder) = vm.onSurfaceGone(h.surface)
                    })
                }
            },
            update = { it.holder.setFixedSize(size.width, size.height) },
            // On Android 10 a SurfaceView erases everything drawn before it, across the whole
            // window, unless it is clipped. That made the top bar invisible.
            modifier = Modifier.fillMaxSize().clipToBounds(),
        )
        if (ui.settings.grid) Grid()
        if (ui.settings.level && running) Level(vm, deviceDegrees)
        ui.focus?.let { FocusRing(it, vm) }
        if (ui.evLimit > 0f && (ui.focus != null || ui.ev != 0f)) {
            ExposureSlider(ui, vm, Modifier.align(Alignment.CenterEnd).padding(end = 6.dp))
        }
        ExposureBlink(ui.exposures, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(Color.Black))
    }
}

@Composable
private fun displayDegrees(): Int {
    LocalConfiguration.current // Read so that a rotation runs this again.
    return when (LocalView.current.display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }
}

@Composable
private fun Grid() = Canvas(Modifier.fillMaxSize()) {
    val line = Color.White.copy(alpha = 0.35f)
    for (i in 1..2) {
        val x = size.width * i / 3
        val y = size.height * i / 3
        drawLine(line, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
    }
}

/** Two short fixed marks and a line that follows the true horizon. It turns yellow when level. */
@Composable
private fun Level(vm: CameraViewModel, deviceDegrees: Int) {
    val tilt by vm.tilt.collectAsStateWithLifecycle()
    val t = tilt ?: return
    // Beyond this the tilt is clearly deliberate, so the line gets out of the way.
    if (abs(t) > 20f) return
    val straight = abs(t) < 0.7f
    Canvas(Modifier.fillMaxSize()) {
        val half = 44.dp.toPx()
        val mark = 16.dp.toPx()
        val gap = 8.dp.toPx()
        val faint = Color.White.copy(alpha = 0.7f)
        rotate(-deviceDegrees.toFloat()) {
            drawLine(faint, center.copy(x = center.x - half - gap - mark), center.copy(x = center.x - half - gap), 1.5.dp.toPx(), StrokeCap.Round)
            drawLine(faint, center.copy(x = center.x + half + gap), center.copy(x = center.x + half + gap + mark), 1.5.dp.toPx(), StrokeCap.Round)
            rotate(if (straight) 0f else t) {
                drawLine(
                    if (straight) Accent else Color.White, center.copy(x = center.x - half), center.copy(x = center.x + half),
                    1.5.dp.toPx(), StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun FocusRing(at: FocusTarget, vm: CameraViewModel) {
    val phase by vm.focusPhase.collectAsStateWithLifecycle()
    val grow = remember { Animatable(1f) }
    LaunchedEffect(at) { grow.snapTo(1.35f); grow.animateTo(1f, tween(200)) }
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(
            color = when (phase) { AfPhase.FOCUSED -> Accent; AfPhase.NOT_FOCUSED -> Color.White.copy(alpha = 0.45f); else -> Color.White },
            radius = 34.dp.toPx() * grow.value,
            center = Offset(at.u * size.width, at.v * size.height),
            style = Stroke(1.75.dp.toPx()),
        )
    }
}

/** Drag up for a brighter picture and down for a darker one. */
@Composable
private fun ExposureSlider(ui: CameraUiState, vm: CameraViewModel, modifier: Modifier) {
    val now by rememberUpdatedState(ui)
    val label = stringResource(R.string.exposure)
    Canvas(
        modifier.width(48.dp).height(200.dp)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(now.ev, -now.evLimit..now.evLimit)
                setProgress { vm.setEv(it); true }
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dy -> change.consume(); vm.setEv(now.ev - dy / this.size.height * 2 * now.evLimit) }
            }
    ) {
        val x = size.width / 2
        val top = 12.dp.toPx()
        val span = size.height - 2 * top
        val y = top + span * (0.5f - ui.ev / ui.evLimit / 2)
        drawLine(Color.White.copy(alpha = 0.55f), Offset(x, top), Offset(x, top + span), 2.dp.toPx(), StrokeCap.Round)
        drawLine(Color.White, Offset(x - 6.dp.toPx(), top + span / 2), Offset(x + 6.dp.toPx(), top + span / 2), 2.dp.toPx(), StrokeCap.Round)
        drawCircle(Accent, 9.dp.toPx(), Offset(x, y))
    }
}
