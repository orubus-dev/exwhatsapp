package app.orubus.exwa.ui.theme

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * exwa accents. Default is WhatsApp green — the exact-replica look.
 * Blurple (the Discord-referenced accent) stays; MONO turns the accent off
 * completely — pure black & white, alternating: dark ink on paper surfaces,
 * paper white on ink surfaces.
 */
enum class Accent(val id: String, val label: String, val primary: Color, val dim: Color) {
    WHATSAPP("whatsapp", "WhatsApp", Color(0xFF00A884), Color(0xFF00704A)),
    BLURPLE("blurple", "Blurple", Color(0xFF5865F2), Color(0xFF4752C4)),
    EMERALD("emerald", "Emerald", Color(0xFF23A559), Color(0xFF1A8348)),
    AQUA("aqua", "Aqua", Color(0xFF00A8FC), Color(0xFF0283C6)),
    GOLD("gold", "Gold", Color(0xFFF0B232), Color(0xFFC28D1B)),
    CRIMSON("crimson", "Crimson", Color(0xFFF23F43), Color(0xFFC42E32)),
    FUCHSIA("fuchsia", "Fuchsia", Color(0xFFEB459E), Color(0xFFC02F7E)),
    LAVENDER("lavender", "Lavender", Color(0xFFA970FF), Color(0xFF8A54D9)),
    MINT("mint", "Mint", Color(0xFF1ABC9C), Color(0xFF149381)),
    MOON("moon", "Moon Chrome", Color(0xFFC9D6E3), Color(0xFF8FA3BC)),
    MONO("mono", "Monochrome", Color(0xFF14181F), Color(0xFF14181F));

    /** TRUE when this accent is the black-and-white alternating mode. */
    val isMono: Boolean get() = this == MONO

    companion object {
        fun byId(id: String): Accent = entries.firstOrNull { it.id == id } ?: WHATSAPP
    }
}

/** Ink & paper — the fixed duotone every screen is drawn on. */
object Duo {
    val Ink = Color(0xFF14181F)
    val Paper = Color(0xFFF7F8FA)
    val Muted = Color(0xFF6B7280)
}

private val DarkBg = Color(0xFF0A0D12)
private val DarkSurface = Color(0xFF10141B)
private val DarkSurfaceHi = Color(0xFF161B24)
private val DarkOutline = Color(0xFF232B38)
private val DarkText = Color(0xFFF3F6F4)
private val DarkTextDim = Color(0xFFA6ADA9)

private val LightBg = Color(0xFFF2F4F8)
private val LightSurface = Color(0xFFFAFBFE)
private val LightOutline = Color(0xFFD4DCE6)

private val DarkScheme = darkColorScheme(
    primary = Accent.MOON.primary,
    onPrimary = Color(0xFF0A0D12),
    secondary = Accent.MOON.dim,
    background = app.orubus.exwa.ui.theme.palFor(true).bg,
    onBackground = DarkText,
    surface = app.orubus.exwa.ui.theme.palFor(true).surface,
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
    background = app.orubus.exwa.ui.theme.palFor(false).bg,
    onBackground = Color(0xFF131714),
    surface = app.orubus.exwa.ui.theme.palFor(false).surface,
    onSurface = Color(0xFF131714),
    surfaceContainerHigh = LightSurface,
    surfaceVariant = Color(0xFFE6EAF1),
    onSurfaceVariant = Color(0xFF4A5450),
    outline = LightOutline
)

/**
 * Accent color as it should be painted on a DARK (ink) surface: in mono
 * mode that is paper white — the alternation that keeps the screen pure
 * black & white. Colored accents stay themselves.
 */
fun Accent.onInk(): Color = if (isMono) Duo.Paper else primary

/**
 * Accent color as it should be painted on a LIGHT (paper) surface: in mono
 * mode that is near-black ink. Colored accents stay themselves.
 */
fun Accent.onPaper(): Color = if (isMono) Duo.Ink else primary

@Composable
fun ExwaTheme(
    accent: Accent = Accent.WHATSAPP,
    typeName:String="",
    ios: Boolean = false,
    style: CollectionStyle? = null,
    darkMode: String = "dark", // system | dark | light
    content: @Composable () -> Unit
) {
    val dark = when (darkMode) {
        "dark", "amoled" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val scheme = if (dark) DarkScheme else LightScheme
    // mono alternates: near-white accent on the dark canvas, ink on light
    val primary = when {
        accent.isMono && dark -> DarkText
        accent.isMono -> Duo.Ink
        dark && ios && accent==Accent.WHATSAPP -> Color(0xFF1DB657)
        dark -> accent.primary
        else -> accent.dim
    }
    val ink = if (dark) Color.White else Color.Black
    val styled=style?.palette(dark)
    val background = (styled ?: palFor(dark)).pill
    var readable = primary
    repeat(12) {
        val a = readable.luminance()
        val b = background.luminance()
        if ((maxOf(a,b)+.05f)/(minOf(a,b)+.05f) < 4.5f) readable = lerp(readable,ink,.07f)
    }
    val basePalette=styled ?: palFor(dark).let {if(ios && dark) it.copy(bg=Color(0xFF0C0D0C),pill=Color(0xFF212221),
        bubbleIn=Color(0xFF1D1D1C),textDim=Color(0xFFA5A6A5)) else it}
    val palette=if(darkMode=="amoled") basePalette.copy(bg=Color.Black,surface=Color.Black) else basePalette
    val tinted = scheme.copy(
        background=palette.bg,
        onBackground=palette.text,
        surface=palette.surface,
        onSurface=palette.text,
        surfaceVariant=palette.pill,
        onSurfaceVariant=palette.textDim,
        surfaceContainerLowest=palette.bg,
        surfaceContainerLow=lerp(palette.bg,palette.surface,.65f),
        surfaceContainer=palette.surface,
        surfaceContainerHigh=palette.surfaceHi,
        surfaceContainerHighest=palette.pill,
        inverseSurface=palette.text,
        inverseOnSurface=palette.bg,
        surfaceTint=readable,
        outlineVariant=styled?.outline ?: scheme.outlineVariant,
        primary = readable,
        onPrimary = if (readable.luminance() > .179f) Color.Black else Color.White,
        secondary = accent.dim,
        tertiary = accent.dim
    )
    // the surface palette rides the same switch — screens paint from the
    // palette, never from hardcoded ink, so light mode is GLOBAL
    androidx.compose.runtime.CompositionLocalProvider(
        LocalCollection provides style, LocalPal provides palette
    ) {
        MaterialTheme(colorScheme = tinted, typography=androidx.compose.runtime.remember(typeName){typography(typeName)}) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides tinted.onBackground,
                content = content
            )
        }
    }
}
