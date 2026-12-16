package app.orubus.exwa.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * exwa accents. Default is Blurple — the Discord-referenced accent of the
 * monochrome login. Deliberately NOT WhatsApp green.
 */
enum class Accent(val id: String, val label: String, val primary: Color, val dim: Color) {
    BLURPLE("blurple", "Blurple", Color(0xFF5865F2), Color(0xFF4752C4)),
    MOON("moon", "Moon Chrome", Color(0xFFC9D6E3), Color(0xFF8FA3BC)),
    EMBER("ember", "Ember", Color(0xFFFF8A5B), Color(0xFFC96A45)),
    INDIGO("indigo", "Indigo", Color(0xFF8B9CFF), Color(0xFF6474C9)),
    MINT("mint", "Mint", Color(0xFF7FE0C3), Color(0xFF58B39A)),
    ROSE("rose", "Rose", Color(0xFFFF8FA3), Color(0xFFC96B7D));

    companion object {
        fun byId(id: String): Accent = entries.firstOrNull { it.id == id } ?: BLURPLE
    }
}

private val DarkBg = Color(0xFF0A0D12)
private val DarkSurface = Color(0xFF10141B)
private val DarkSurfaceHi = Color(0xFF161B24)
private val DarkOutline = Color(0xFF232B38)
private val DarkText = Color(0xFFE7EDF5)
private val DarkTextDim = Color(0xFF93A1B5)

private val LightBg = Color(0xFFF2F4F8)
private val LightSurface = Color(0xFFFAFBFE)
private val LightOutline = Color(0xFFD4DCE6)

private val DarkScheme = darkColorScheme(
    primary = Accent.MOON.primary,
    onPrimary = Color(0xFF0A0D12),
    secondary = Accent.MOON.dim,
    background = DarkBg,
    onBackground = DarkText,
    surface = DarkSurface,
    onSurface = DarkText,
    surfaceVariant = DarkSurfaceHi,
    onSurfaceVariant = DarkTextDim,
    surfaceContainer = DarkSurfaceHi,
    surfaceContainerHigh = DarkSurfaceHi,
    surfaceContainerLow = DarkSurface,
    outline = DarkOutline,
    outlineVariant = DarkOutline
)

private val LightScheme = lightColorScheme(
    primary = Accent.MOON.dim,
    onPrimary = Color.White,
    background = LightBg,
    onBackground = Color(0xFF1A2027),
    surface = LightSurface,
    onSurface = Color(0xFF1A2027),
    surfaceVariant = Color(0xFFE6EAF1),
    onSurfaceVariant = Color(0xFF5B6675),
    outline = LightOutline
)

@Composable
fun ExwaTheme(
    accent: Accent = Accent.MOON,
    darkMode: String = "dark", // system | dark | light
    content: @Composable () -> Unit
) {
    val dark = when (darkMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val scheme = if (dark) DarkScheme else LightScheme
    // recolor primary per accent while keeping the dark glass canvas
    val tinted = if (dark) {
        scheme.copy(
            primary = accent.primary,
            onPrimary = DarkBg,
            secondary = accent.dim,
            tertiary = accent.dim
        )
    } else {
        scheme.copy(
            primary = accent.dim,
            secondary = accent.dim,
            tertiary = accent.dim
        )
    }
    MaterialTheme(colorScheme = tinted, content = content)
}
