package app.prosensor.ui

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.prosensor.CameraUiState
import app.prosensor.CameraViewModel
import app.prosensor.R
import app.prosensor.Screen
import app.prosensor.core.capability.CapabilityEngine
import app.prosensor.core.capability.FeatureResult
import app.prosensor.core.capability.Lens
import app.prosensor.core.capability.ReportText
import app.prosensor.core.capability.Support
import app.prosensor.core.stream.PhotoFormat
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun PermissionScreen(blocked: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(32.dp).widthIn(max = 480.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.permission_title), color = Color.White, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(if (blocked) R.string.permission_blocked else R.string.permission_body), color = Quiet, style = MaterialTheme.typography.bodyLarge)
        Button(if (blocked) onOpenSettings else onAllow) {
            Text(stringResource(if (blocked) R.string.permission_settings else R.string.permission_allow))
        }
    }
}

@Composable
private fun Page(title: String, onBack: () -> Unit, action: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), tint = Color.White) }
            Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() })
            action()
        }
        LazyColumn(Modifier.fillMaxSize(), content = content)
    }
}

@Composable
private fun Section(title: String) = Text(
    title, color = Accent, style = MaterialTheme.typography.titleSmall,
    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 6.dp).semantics { heading() },
)

@Composable
private fun Words(title: String, detail: String?, modifier: Modifier) {
    Column(modifier) {
        Text(title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(detail, color = Quiet, style = MaterialTheme.typography.bodyMedium)
    }
}

private val RowPadding = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 10.dp)

@Composable
private fun SwitchRow(title: String, detail: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.toggleable(on, role = Role.Switch, onValueChange = onChange).then(RowPadding), verticalAlignment = Alignment.CenterVertically) {
        Words(title, detail, Modifier.weight(1f).padding(end = 16.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
private fun FormatRow(title: String, detail: String, format: PhotoFormat, ui: CameraUiState, vm: CameraViewModel) {
    val available = format in ui.formats
    val selected = ui.settings.format == format
    Row(
        Modifier.selectable(selected, enabled = available, role = Role.RadioButton) { vm.change { it.copy(format = format) } }
            .then(RowPadding).graphicsLayer { alpha = if (available) 1f else 0.5f },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Words(title, if (available) detail else stringResource(R.string.format_unavailable), Modifier.weight(1f).padding(end = 16.dp))
        RadioButton(selected = selected, onClick = null, enabled = available)
    }
}

@Composable
fun SettingsScreen(ui: CameraUiState, vm: CameraViewModel) {
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (answers.values.any { it }) vm.change { it.copy(location = true) }
    }
    val s = ui.settings
    Page(stringResource(R.string.settings), onBack = { vm.show(Screen.CAMERA) }) {
        item { Section(stringResource(R.string.section_photo)) }
        item { FormatRow(stringResource(R.string.format_jpeg), stringResource(R.string.format_jpeg_detail), PhotoFormat.JPEG, ui, vm) }
        item { FormatRow(stringResource(R.string.format_heif), stringResource(R.string.format_heif_detail), PhotoFormat.HEIF, ui, vm) }
        item { FormatRow(stringResource(R.string.format_raw), stringResource(R.string.format_raw_detail), PhotoFormat.RAW_JPEG, ui, vm) }
        item { FormatRow(stringResource(R.string.format_raw_only), stringResource(R.string.format_raw_only_detail), PhotoFormat.RAW, ui, vm) }
        item { SwitchRow(stringResource(R.string.save_space), stringResource(R.string.save_space_detail), s.saveSpace) { on -> vm.change { it.copy(saveSpace = on) } } }
        item { Section(stringResource(R.string.section_viewfinder)) }
        item { SwitchRow(stringResource(R.string.grid), null, s.grid) { on -> vm.change { it.copy(grid = on) } } }
        item { SwitchRow(stringResource(R.string.level), null, s.level) { on -> vm.change { it.copy(level = on) } } }
        item { SwitchRow(stringResource(R.string.shutter_sound), null, s.shutterSound) { on -> vm.change { it.copy(shutterSound = on) } } }
        item { Section(stringResource(R.string.section_privacy)) }
        item {
            SwitchRow(stringResource(R.string.location), stringResource(R.string.location_detail), s.location) { on ->
                if (on) askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else vm.change { it.copy(location = false) }
            }
        }
        item { Section(stringResource(R.string.section_phone)) }
        item {
            Row(Modifier.clickable(role = Role.Button) { vm.show(Screen.CAPABILITIES) }.then(RowPadding), verticalAlignment = Alignment.CenterVertically) {
                Words(stringResource(R.string.capabilities), stringResource(R.string.capabilities_detail), Modifier.weight(1f))
                Icon(painterResource(R.drawable.ic_chevron), null, tint = Quiet)
            }
        }
    }
}

@Composable
fun CapabilityScreen(ui: CameraUiState, vm: CameraViewModel) {
    val report = ui.report ?: return
    val context = LocalContext.current
    val shareTitle = stringResource(R.string.share)
    Page(
        stringResource(R.string.capabilities), onBack = { vm.show(Screen.SETTINGS) },
        action = {
            IconButton({
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ReportText.build(report))
                context.startActivity(Intent.createChooser(send, shareTitle))
            }) { Icon(painterResource(R.drawable.ic_share), shareTitle, tint = Color.White) }
        },
    ) {
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${report.device.displayName}, Android ${report.device.androidRelease}", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.capabilities_intro), color = Quiet, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (report.rearLenses.isNotEmpty()) {
            item { Section(stringResource(R.string.rear_lenses)) }
            items(report.rearLenses) { LensRow(it, report.device.camera(it.physicalId)?.apertures?.firstOrNull()) }
        }
        report.features.groupBy { it.feature.group }.forEach { (group, results) ->
            item { Section(group.title) }
            items(results) { FeatureRow(it) }
        }
    }
}

@Composable
private fun LensRow(lens: Lens, aperture: Float?) {
    val facts = listOfNotNull(
        lens.equivalentFocalLengthMm?.let { stringResource(R.string.equivalent, it.roundToInt()) },
        aperture?.let { stringResource(R.string.aperture, String.format(Locale.US, "%.1f", it)) },
    )
    Row(RowPadding, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(CapabilityEngine.zoomLabel(lens.magnification), color = Color.White, style = MaterialTheme.typography.bodyLarge)
        Text(facts.joinToString("   "), color = Quiet, style = Figures)
    }
}

@Composable
private fun FeatureRow(r: FeatureResult) {
    Column {
        Row(RowPadding, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(r.feature.title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                Text(r.detail, color = Quiet, style = MaterialTheme.typography.bodyMedium)
                if (r.support == Support.SUPPORTED && !r.feature.inApp) {
                    Text(stringResource(R.string.not_in_app), color = Accent, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Text(
                stringResource(when (r.support) { Support.SUPPORTED -> R.string.support_yes; Support.ALTERNATIVE -> R.string.support_other; Support.UNSUPPORTED -> R.string.support_no }),
                color = if (r.support == Support.SUPPORTED) Color.White else Quiet, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 2.dp),
            )
        }
        HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Color(0xFF242428))
    }
}
