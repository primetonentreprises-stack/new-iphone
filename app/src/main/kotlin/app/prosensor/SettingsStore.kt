package app.prosensor

import android.content.Context
import app.prosensor.core.stream.AspectRatio
import app.prosensor.core.stream.PhotoFormat

data class Settings(
    val format: PhotoFormat = PhotoFormat.JPEG,
    val saveSpace: Boolean = false,
    val aspect: AspectRatio = AspectRatio.FOUR_THREE,
    val grid: Boolean = false,
    val level: Boolean = true,
    val shutterSound: Boolean = true,
    val location: Boolean = false,
    val histogram: Boolean = true,
    val peaking: Boolean = false,
    val zebra: Boolean = false,
) {
    val quality: Int get() = if (saveSpace) 85 else 96
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): Settings {
        val d = Settings()
        return Settings(
            // A name saved by another version of the app may no longer exist.
            format = PhotoFormat.entries.firstOrNull { it.name == prefs.getString("format", null) } ?: d.format,
            saveSpace = prefs.getBoolean("saveSpace", d.saveSpace),
            aspect = AspectRatio.entries.firstOrNull { it.name == prefs.getString("aspect", null) } ?: d.aspect,
            grid = prefs.getBoolean("grid", d.grid),
            level = prefs.getBoolean("level", d.level),
            shutterSound = prefs.getBoolean("shutterSound", d.shutterSound),
            location = prefs.getBoolean("location", d.location),
            histogram = prefs.getBoolean("histogram", d.histogram),
            peaking = prefs.getBoolean("peaking", d.peaking),
            zebra = prefs.getBoolean("zebra", d.zebra),
        )
    }

    fun save(s: Settings) {
        prefs.edit()
            .putString("format", s.format.name).putBoolean("saveSpace", s.saveSpace).putString("aspect", s.aspect.name)
            .putBoolean("grid", s.grid).putBoolean("level", s.level)
            .putBoolean("shutterSound", s.shutterSound).putBoolean("location", s.location)
            .putBoolean("histogram", s.histogram).putBoolean("peaking", s.peaking).putBoolean("zebra", s.zebra)
            .apply()
    }
}
