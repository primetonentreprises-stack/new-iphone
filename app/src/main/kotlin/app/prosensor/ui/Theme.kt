package app.prosensor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** The one accent color. It marks what is active and nothing else. */
val Accent = Color(0xFFFFC247)
/** Behind controls that sit on top of the picture, so they stay readable over any scene. */
val Scrim = Color(0x8A101012)
val Panel = Color(0xFF17171A)
val Quiet = Color(0xFFA9A9B2)

/** Figures of equal width, so changing numbers do not jitter. */
val Figures = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")

@Composable
fun ProSensorTheme(content: @Composable () -> Unit) = MaterialTheme(
    // Always dark: a bright interface around the viewfinder makes exposure hard to judge.
    colorScheme = darkColorScheme(
        primary = Accent, onPrimary = Color.Black, background = Color.Black, onBackground = Color.White,
        surface = Color.Black, onSurface = Color.White, surfaceVariant = Panel, onSurfaceVariant = Quiet, outline = Color(0xFF6E6E78),
    ),
    typography = Typography(
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
        titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    ),
    content = content,
)
