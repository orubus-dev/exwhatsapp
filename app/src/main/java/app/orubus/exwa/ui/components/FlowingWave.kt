package app.orubus.exwa.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * The wavy demarcation between the ink half and the paper half — flowing,
 * not static. A continuously drifting two-sine edge, traced once with the
 * accent; the ink fill rides exactly on the animated edge so the two
 * halves breathe together.
 *
 * Self-contained: no dependency on screens or theme objects — pass the
 * colors in. Per-frame cost is one small path rebuild, negligible on the
 * login screen which intentionally uses no shaders at all.
 *
 * Usage: `Modifier.flowingWave(ink, edge)` on the container Box whose
 * bottom edge should end in the wave.
 */
fun Modifier.flowingWave(
    ink: Color,
    edge: Color,
    phase: androidx.compose.runtime.State<Float>,
    amplitude: Dp = 20.dp,
    base: Dp = 66.dp,
    edgeWidth: Dp = 2.5.dp
): Modifier = drawBehind {
    drawWaveShape(ink, edge, phase.value, amplitude.toPx(), base.toPx(), edgeWidth.toPx())
}

/** Animate on entry and after a pairing state change, then leave the form idle. */
@Composable
fun rememberWavePhase(key:Any?,motion:Boolean): androidx.compose.runtime.State<Float> {
    val phase=androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(key,motion) {
        if(motion)phase.animateTo(phase.value+(2*PI).toFloat(),tween(3200,easing=LinearEasing))
    }
    return phase.asState()
}

private fun DrawScope.drawWaveShape(
    ink: Color,
    edge: Color,
    phase: Float,
    amp: Float,
    base: Float,
    edgeWidth: Float
) {
    val w = size.width
    val step = w / 40f
    // base is measured UP FROM the bottom edge of the container — the wave
    // center line sits `base` above it, oscillating ±amplitude
    val centerFromTop = size.height - base

    // the flowing edge: two superposed sines drifting at different rates,
    // which reads as water instead of a rigid zig-zag
    fun edgeY(x: Float): Float {
        val t = x / w
        val a = sin(2f * PI.toFloat() * (t - phase / (2f * PI.toFloat())))
        val b = sin(2f * PI.toFloat() * (1.37f * t + phase / (2f * PI.toFloat()) * 0.62f))
        return centerFromTop + amp * (0.72f * a + 0.28f * b)
    }

    // ink fill: from the top of the half down to the animated edge
    val fill = Path().apply {
        moveTo(0f, 0f)
        var x = 0f
        while (x < w) {
            lineTo(x, edgeY(x))
            x += step
        }
        lineTo(w, edgeY(w))
        lineTo(w, 0f)
        close()
    }
    drawPath(fill, ink)

    // accent trace on the edge itself
    val trace = Path().apply {
        moveTo(0f, edgeY(0f))
        var x = 0f
        while (x < w) {
            lineTo(x, edgeY(x))
            x += step
        }
        lineTo(w, edgeY(w))
    }
    drawPath(trace, edge, style = Stroke(width = edgeWidth))
}
