package app.prosensor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.prosensor.ui.CameraScreen
import app.prosensor.ui.CapabilityScreen
import app.prosensor.ui.PermissionScreen
import app.prosensor.ui.ProSensorTheme
import app.prosensor.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val vm: CameraViewModel by viewModels()
    private var allowed by mutableStateOf(false)
    private var blocked by mutableStateOf(false)

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Android stops showing the question after repeated refusals. Only system settings help then.
        blocked = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        allowed = granted
        vm.onForeground(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
        setContent {
            ProSensorTheme {
                val ui by vm.ui.collectAsStateWithLifecycle()
                BackHandler(enabled = ui.screen != Screen.CAMERA) {
                    vm.show(if (ui.screen == Screen.CAPABILITIES) Screen.SETTINGS else Screen.CAMERA)
                }
                when {
                    !allowed -> PermissionScreen(blocked, onAllow = { askCamera.launch(Manifest.permission.CAMERA) }, onOpenSettings = ::openAppSettings)
                    ui.screen == Screen.SETTINGS -> SettingsScreen(ui, vm)
                    ui.screen == Screen.CAPABILITIES -> CapabilityScreen(ui, vm)
                    else -> CameraScreen(ui, vm)
                }
            }
        }
    }

    /** The permission is checked each time, because it can be withdrawn while the app is away. */
    override fun onStart() {
        super.onStart()
        allowed = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        vm.onForeground(allowed)
    }

    override fun onStop() {
        super.onStop()
        vm.onBackground()
    }

    /** The volume keys work as a shutter button on the camera screen. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isShutterKey(keyCode)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) vm.shutter()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = isShutterKey(keyCode) || super.onKeyUp(keyCode, event)

    private fun isShutterKey(code: Int) = allowed && vm.ui.value.screen == Screen.CAMERA &&
        (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_CAMERA)

    private fun openAppSettings() = startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}
