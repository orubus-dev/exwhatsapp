package app.orubus.exwa.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.orubus.ui.glass.GlassStyle

private val callOptics = GlassStyle(
    blur = 2.4.dp, edgeWidth = 11.dp, distort = 7.dp, flow = .6.dp,
    dispersion = .32f, depth = .36f, spec = 1.35f, sat = 1.04f,
    tint = Color.Transparent, fallbackAlpha = .10f, corner = 26.dp
)
private val rim = Brush.sweepGradient(listOf(
    Color(0x609beed8), Color(0x1affffff), Color(0x98cea6ff), Color(0x38cca3ff),
    Color(0xbaffffff), Color(0x96a3ffdb), Color(0x22ffffff), Color(0x609beed8)
))

@Composable
internal fun Modifier.callLens(tint: Color = Color.Transparent, active: Boolean = false): Modifier =
    exwaLiquidGlass(CircleShape, callOptics, dark = true, alexandrite = true)
        .clip(CircleShape)
        .background(if (active) Color(0x238affd6) else tint)
        .border(.85.dp, rim, CircleShape)
        .then(if (active) Modifier.border(1.6.dp, Color(0x99abffe1), CircleShape) else Modifier)
