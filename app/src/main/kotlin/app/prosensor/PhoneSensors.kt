package app.prosensor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.OrientationEventListener
import app.prosensor.core.geometry.Geometry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How the phone is being held: for photo rotation, upright icons and the level line. */
class PhoneOrientation(context: Context) {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val gravity: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _degrees = MutableStateFlow(0)
    /** Clockwise turn from the phone's natural position: 0, 90, 180 or 270. */
    val degrees: StateFlow<Int> = _degrees.asStateFlow()
    private val _tilt = MutableStateFlow<Float?>(null)
    /** Degrees off level, or null when the phone lies flat. */
    val tilt: StateFlow<Float?> = _tilt.asStateFlow()

    private val rotation = object : OrientationEventListener(context) {
        override fun onOrientationChanged(raw: Int) { _degrees.value = Geometry.snapDeviceRotation(raw, _degrees.value) }
    }
    private val leveler = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) { _tilt.value = Geometry.horizonTilt(e.values[0], e.values[1], e.values[2]) }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start() {
        if (rotation.canDetectOrientation()) rotation.enable()
        gravity?.let { sensors.registerListener(leveler, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        rotation.disable()
        sensors.unregisterListener(leveler)
        _tilt.value = null
    }
}

/** Keeps a recent position ready while the camera is open, only if the user turned this on. */
class LocationTagger(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var newest: Location? = null
    private var running = false
    // Written out in full because Android 10 requires every method to exist.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) { newest = location }
        @Deprecated("Deprecated in Android 10")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun hasPermission() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun start() {
        if (running || !hasPermission()) return
        running = true
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in manager.allProviders }.forEach { p ->
            try {
                manager.getLastKnownLocation(p)?.let { l -> if (newest == null || l.elapsedRealtimeNanos > newest!!.elapsedRealtimeNanos) newest = l }
                manager.requestLocationUpdates(p, 10_000L, 10f, listener, Looper.getMainLooper())
            } catch (e: SecurityException) {
                Log.i("LocationTagger", "No access to $p") // GPS needs precise location, which the user may have declined.
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        manager.removeUpdates(listener)
        newest = null
    }

    /** An old position would put a wrong place in the photo, so none is better. */
    fun current(): Location? = newest?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 5 * 60 * 1_000_000_000L }
}
