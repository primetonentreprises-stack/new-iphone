package app.prosensor.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.prosensor.CameraMode
import app.prosensor.CameraUiState
import app.prosensor.CameraViewModel
import app.prosensor.Dial
import app.prosensor.DialModel
import app.prosensor.ProDials
import app.prosensor.R
import app.prosensor.core.manual.ExposureScale
import app.prosensor.core.manual.FrameAnalyzer
import app.prosensor.core.manual.FrameStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ModeSelector(ui: CameraUiState, vm: CameraViewModel) {
    Row(Modifier.fillMaxWidth().height(40.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CameraMode.entries.forEach { mode ->
            val on = mode == ui.mode
            Box(
                Modifier.height(40.dp).clip(CircleShape).clickable(role = Role.Tab) { vm.setMode(mode) }
                    .semantics { selected = on }.padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (mode == CameraMode.PRO) R.string.mode_pro else R.string.mode_photo),
                    color = if (on) Accent else Color.White, style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

/** The five values that make a photo, always showing what the camera is really using. */
@Composable
fun ProTiles(ui: CameraUiState, vm: CameraViewModel) {
    val live by vm.live.collectAsStateWithLifecycle()
    val resources = LocalContext.current.resources
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Dial.entries.forEach { d ->
            val m = ProDials.model(d, ui, live, resources) ?: return@forEach
            val open = ui.pro.open == d
            val title = stringResource(d.title)
            val state = stringResource(if (m.isManual) R.string.state_manual else if (m.isLocked) R.string.state_locked else R.string.dial_auto)
            Column(
                Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(10.dp)).background(if (open) Panel else Color.Transparent)
                    .clickable(role = Role.Button) { vm.openDial(d, m.unavailable) }
                    .semantics(mergeDescendants = true) { contentDescription = "$title, ${m.value}"; stateDescription = state },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, color = Quiet, fontSize = 11.sp, maxLines = 1)
                    if (m.isLocked && !m.isManual) Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(10.dp), tint = Accent)
                }
                Text(
                    m.value, style = Figures, maxLines = 1,
                    color = when { m.unavailable != null -> Quiet; m.isManual || m.isLocked -> Accent; else -> Color.White },
                )
            }
        }
    }
}

@Composable
fun OpenDial(ui: CameraUiState, vm: CameraViewModel) {
    val live by vm.live.collectAsStateWithLifecycle()
    val m = ui.pro.open?.let { ProDials.model(it, ui, live, LocalContext.current.resources) } ?: return
    Row(
        Modifier.fillMaxWidth().background(Color(0xD0101012)).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        DialButton(stringResource(R.string.dial_auto), active = !m.isManual && !m.isLocked) { vm.dialAuto(m.dial) }
        Ruler(m, Modifier.weight(1f)) { vm.dialTo(m.dial, it) }
        if (m.canLock) DialButton(stringResource(R.string.dial_lock), active = m.isLocked && !m.isManual) { vm.toggleLock(m.dial) }
        else Box(Modifier.width(56.dp))
    }
}

@Composable
private fun DialButton(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.width(56.dp).height(64.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).semantics { selected = active },
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (active) Accent else Color.White, style = MaterialTheme.typography.titleSmall) }
}

@Composable
private fun Ruler(m: DialModel, modifier: Modifier, onIndex: (Int) -> Unit) {
    val now by rememberUpdatedState(m)
    val set by rememberUpdatedState(onIndex)
    val view = LocalView.current
    val gap = if (m.labels.size > 60) 6.dp else 14.dp
    val title = stringResource(m.dial.title)
    fun choose(i: Int) {
        val to = i.coerceIn(0, (now.labels.size - 1).coerceAtLeast(0))
        if (to != now.index || !now.isManual) { set(to); view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }
    Column(modifier.height(64.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(m.value, color = if (m.isManual) Accent else Color.White, style = Figures.copy(fontSize = 16.sp), textAlign = TextAlign.Center)
        Canvas(
            Modifier.fillMaxWidth().height(34.dp).pointerInput(m.dial) {
                var start = 0; var moved = 0f
                detectHorizontalDragGestures(onDragStart = { start = now.index; moved = 0f }) { change, dx ->
                    change.consume(); moved -= dx
                    choose(start + (moved / gap.toPx()).roundToInt())
                }
            }.semantics {
                contentDescription = "$title dial"; stateDescription = now.value
                progressBarRangeInfo = ProgressBarRangeInfo(now.index.toFloat(), 0f..(now.labels.size - 1).coerceAtLeast(1).toFloat())
                setProgress { choose(it.roundToInt()); true }
            }
        ) {
            val step = gap.toPx(); val middle = size.width / 2; val major = if (m.labels.size > 60) 10 else 3
            m.labels.indices.forEach { i ->
                val x = middle + (i - m.index) * step
                if (x in 0f..size.width) {
                    val fade = 1f - abs(x - middle) / middle
                    val tall = if (i % major == 0) 16.dp.toPx() else 9.dp.toPx()
                    drawLine(Color.White.copy(alpha = 0.25f + 0.6f * fade), Offset(x, size.height - tall), Offset(x, size.height), 1.5.dp.toPx(), StrokeCap.Round)
                }
            }
            drawLine(Accent, Offset(middle, size.height - 22.dp.toPx()), Offset(middle, size.height), 2.5.dp.toPx(), StrokeCap.Round)
        }
    }
}

private class AssistFrame(val stats: FrameStats, val marks: ImageBitmap?)

/**
 * Histogram, exposure meter, focus peaking and zebra stripes.
 *
 * They measure a small copy of the viewfinder itself. That works on every phone, whereas asking the
 * camera for one more video stream does not, and what is measured is exactly what is on screen.
 */
@Composable
fun BoxScope.ProAssists(ui: CameraUiState, vm: CameraViewModel, view: SurfaceView?, ratio: Float) {
    val s = ui.settings
    val peaking = s.peaking || (ui.pro.open == Dial.FOCUS && ui.pro.focusStep != null)
    val manual = ui.pro.exposure
    val needed = s.histogram || s.zebra || peaking || manual != null
    var frame by remember { mutableStateOf<AssistFrame?>(null) }
    val wantPeaking by rememberUpdatedState(peaking)
    val wantZebra by rememberUpdatedState(s.zebra)

    LaunchedEffect(view, ratio, needed) {
        frame = null
        if (view == null || !needed) return@LaunchedEffect
        val w = if (ratio < 1f) (LONG_SIDE * ratio).roundToInt() else LONG_SIDE
        val h = if (ratio < 1f) LONG_SIDE else (LONG_SIDE / ratio).roundToInt()
        val copy = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // Two, so that one can be drawn while the other is filled.
        val overlays = List(2) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
        val pixels = IntArray(w * h)
        val analyzer = FrameAnalyzer(w, h)
        var n = 0
        while (true) {
            if (view.copyTo(copy)) {
                n++
                val mark = wantPeaking || wantZebra
                frame = withContext(Dispatchers.Default) {
                    copy.getPixels(pixels, 0, w, 0, 0, w, h)
                    val stats = analyzer.analyze(pixels, wantPeaking, wantZebra, n)
                    val out = if (mark) overlays[n % 2].also { it.setPixels(analyzer.marks, 0, w, 0, 0, w, h) }.asImageBitmap() else null
                    AssistFrame(stats, out)
                }
            }
            delay(70)
        }
    }

    frame?.marks?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    if (s.histogram) frame?.let { Histogram(it.stats, Modifier.align(Alignment.TopStart).padding(10.dp)) }
    if (manual != null) {
        val isoRange = ui.profile?.isoRange
        val dark = if (isoRange != null) ExposureScale.previewShortfall(manual, isoRange) else 0f
        frame?.let { Meter(it.stats.meterEv + dark, it.stats.clipped > 0.3f, Modifier.align(Alignment.TopCenter).padding(top = 64.dp)) }
    }
    Row(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
        AssistToggle(R.drawable.ic_histogram, stringResource(R.string.histogram), s.histogram) { vm.change { it.copy(histogram = !it.histogram) } }
        AssistToggle(R.drawable.ic_peaking, stringResource(R.string.focus_peaking), s.peaking) { vm.change { it.copy(peaking = !it.peaking) } }
        AssistToggle(R.drawable.ic_zebra, stringResource(R.string.zebra), s.zebra) { vm.change { it.copy(zebra = !it.zebra) } }
    }
}

private const val LONG_SIDE = 480

private suspend fun SurfaceView.copyTo(target: Bitmap): Boolean = suspendCancellableCoroutine { done ->
    try {
        PixelCopy.request(this, target, { result -> if (done.isActive) done.resume(result == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
    } catch (e: IllegalArgumentException) {
        done.resume(false) // The surface is gone for a moment, for example while switching cameras.
    }
}

@Composable
private fun AssistToggle(icon: Int, label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(CircleShape).clickable(role = Role.Switch, onClick = onClick).semantics { selected = on },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(34.dp).background(Scrim, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), label, Modifier.size(20.dp), tint = if (on) Accent else Color.White)
        }
    }
}

@Composable
private fun Histogram(stats: FrameStats, modifier: Modifier) {
    val label = stringResource(R.string.histogram)
    Canvas(modifier.width(104.dp).height(46.dp).clip(RoundedCornerShape(6.dp)).background(Scrim).padding(4.dp).semantics { contentDescription = "$label graph" }) {
        val bars = stats.histogram
        val path = Path().apply {
            moveTo(0f, size.height)
            bars.forEachIndexed { i, v -> lineTo(size.width * i / (bars.size - 1), size.height * (1f - v)) }
            lineTo(size.width, size.height); close()
        }
        drawPath(path, Color.White.copy(alpha = 0.85f))
        // A red edge warns that some of the picture is pure white, with no detail left.
        if (stats.clipped > 0.01f) drawRect(Color(0xFFFF3B30), Offset(size.width - 2.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
    }
}

/** Shows how far the manual exposure is from a normal one, in stops. */
@Composable
private fun Meter(ev: Float, isBlown: Boolean, modifier: Modifier) {
    val limit = FrameAnalyzer.METER_LIMIT
    val shown = ev.coerceIn(-limit, limit)
    val good = abs(ev) < 0.5f
    // Pure white has no measurable brightness, so the true value is at least this much.
    val text = (if (abs(ev) > limit || isBlown) (if (ev > 0) ">" else "<") else "") + String.format(Locale.US, "%+.1f", shown)
    val label = stringResource(R.string.exposure_meter)
    Row(
        modifier.clip(CircleShape).background(Scrim).padding(horizontal = 12.dp, vertical = 6.dp).semantics(mergeDescendants = true) { contentDescription = "$label $text" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(Modifier.width(110.dp).height(14.dp)) {
            for (i in -limit.toInt()..limit.toInt()) {
                val x = size.width * (i + limit) / (2 * limit)
                val tall = if (i == 0) size.height else size.height * 0.5f
                drawLine(Color.White.copy(alpha = 0.7f), Offset(x, size.height - tall), Offset(x, size.height), 1.25.dp.toPx())
            }
            val x = size.width * (shown + limit) / (2 * limit)
            drawLine(if (good) Accent else Color.White, Offset(x, 0f), Offset(x, size.height), 3.dp.toPx(), StrokeCap.Round)
        }
        Text(text, color = if (good) Accent else Color.White, style = Figures.copy(fontWeight = FontWeight.SemiBold))
    }
}
