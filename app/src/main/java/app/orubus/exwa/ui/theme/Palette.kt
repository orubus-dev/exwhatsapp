package app.orubus.exwa.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The exwa palette — one source of truth for EVERY surface color, in both
 * inks. Screens used to hardcode the iOS-dark replica hexes, which is why
 * the light theme only ever reached the nav bar: the screens painted their
 * own ink no matter what the theme said. Every color below now resolves
 * through the active theme; a screen that paints [LocalPal] values is
 * correct in dark AND light, with proper text contrast in both.
 */
data class Pal(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceHi: Color,
    val pill: Color,          // search pill, chips, wells
    val rowPressed: Color,
    val text: Color,
    val textDim: Color,
    val textFaint: Color,
    val divider: Color,
    val outline: Color,
    val bubbleIn: Color,      // received bubble
    val bubbleOut: Color,     // sent bubble (accent-tinted at use site)
)

/** Provided by ExwaTheme — screens read it instead of hardcoding hexes. */
val LocalPal = staticCompositionLocalOf<Pal> { DarkPal }

/** iOS WhatsApp dark replica — the original exact palette. */
private val DarkPal = Pal(
    dark = true,
    bg = Color(0xFF0B0F0D),
    surface = Color(0xFF101418),
    surfaceHi = Color(0xFF161B20),
    pill = Color(0xFF1E2320),
    rowPressed = Color(0xFF161A18),
    text = Color(0xFFF3F6F4),
    textDim = Color(0xFF9AA6A0),
    textFaint = Color(0xFF6B7280),
    divider = Color.White.copy(alpha = 0.08f),
    outline = Color(0xFF232B38),
    bubbleIn = Color(0xFF1E2320),
    bubbleOut = Color(0xFF144D3B),
)

/** iOS WhatsApp light replica — real paper surfaces, AA contrast. */
private val LightPal = Pal(
    dark = false,
    bg = Color(0xFFEFF3F0),
    surface = Color(0xFFFAFBFA),
    surfaceHi = Color(0xFFF1F4F1),
    pill = Color(0xFFE3E8E3),
    rowPressed = Color(0xFFE4E9E4),
    text = Color(0xFF131714),
    textDim = Color(0xFF5B6660),
    textFaint = Color(0xFF7A857E),
    divider = Color.Black.copy(alpha = 0.09f),
    outline = Color(0xFFD6DDD6),
    bubbleIn = Color(0xFFE8EDE8),
    bubbleOut = Color(0xFFD3F2E0),
)

fun palFor(dark: Boolean): Pal = if (dark) DarkPal else LightPal
