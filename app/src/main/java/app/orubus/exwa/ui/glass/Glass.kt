package app.orubus.exwa.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import app.orubus.exwa.glass.blurScreen as blurScreenLib
import app.orubus.exwa.glass.edgeGlow as edgeGlowLib
import app.orubus.exwa.glass.GlassFab as GlassFabLib
import app.orubus.exwa.glass.glassPanel as glassPanelLib

/**
 * Compatibility layer — the liquid glass engine lives in
 * `app.orubus.exwa.glass` (ExwaGlass). These forwards keep existing screens
 * compiling while everything renders through the one library.
 */
@Composable
fun Modifier.glassPanel(
    shape: Shape,
    dark: Boolean = true,
    intensity: Float = 1.0f
): Modifier = this.glassPanelLib(shape, dark, intensity)

fun Modifier.edgeGlow(color: Color, shape: Shape): Modifier = this.edgeGlowLib(color, shape)

fun Modifier.blurScreen(enabled: Boolean): Modifier = this.blurScreenLib(enabled)

@Composable
fun GlassFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    GlassFabLib(onClick = onClick, modifier = modifier, content = content)
}
