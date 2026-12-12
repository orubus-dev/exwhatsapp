package app.orubus.exwa.glass

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * ═══════════════════════════════════════════════════════════════════════
 *  ExwaGlass — the liquid glass graphics library for exwa.
 *
 *  A self-contained rendering toolkit: frost panels, sheen sweeps, edge
 *  refraction, system blur screens, liquid buttons, sheets and chips.
 *  Every glass surface in the app is built from this library so the whole
 *  UI stays one visual system. No screen-level dependencies — screens
 *  depend on this, never the reverse.
 * ═══════════════════════════════════════════════════════════════════════
 */
object ExwaGlass {
    const val FROST_HI: Float = 0.10f
    const val FROST_LO: Float = 0.05f
    const val FROST_HI_LIGHT: Float = 0.65f
    const val FROST_LO_LIGHT: Float = 0.50f
    const val EDGE_HI: Float = 0.35f
    const val EDGE_LO: Float = 0.08f
    const val EDGE_HI_LIGHT: Float = 0.9f
    const val EDGE_LO_LIGHT: Float = 0.4f
    const val SHEEN: Float = 0.10f

    val radiusSheet: Dp = 28.dp
    val radiusPanel: Dp = 24.dp
    val radiusRow: Dp = 18.dp
    val radiusChip: Dp = 16.dp
    val radiusPill: Dp = 14.dp
}

/**
 * The core glass surface: vertical frost gradient + top-left sheen +
 * hairline border with a bright leading edge. `intensity` scales everything.
 */
fun Modifier.glassPanel(
    shape: Shape,
    dark: Boolean = true,
    intensity: Float = 1.0f
): Modifier = this
    .clip(shape)
    .background(
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = (if (dark) ExwaGlass.FROST_HI else ExwaGlass.FROST_HI_LIGHT) * intensity),
                Color.White.copy(alpha = (if (dark) ExwaGlass.FROST_LO else ExwaGlass.FROST_LO_LIGHT) * intensity)
            )
        )
    )
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = ExwaGlass.SHEEN * intensity),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.15f, size.height * 0.05f),
                radius = size.width * 0.9f
            )
        )
    }
    .border(
        width = 0.6.dp,
        brush = Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = (if (dark) ExwaGlass.EDGE_HI else ExwaGlass.EDGE_HI_LIGHT) * intensity),
                Color.White.copy(alpha = (if (dark) ExwaGlass.EDGE_LO else ExwaGlass.EDGE_LO_LIGHT) * intensity)
            )
        ),
        shape = shape
    )

/** A tinted glow bleeding from the element edge — used for focus states. */
fun Modifier.edgeGlow(color: Color, shape: Shape): Modifier = this.border(
    width = 1.dp,
    brush = Brush.radialGradient(
        listOf(color.copy(alpha = 0.55f), Color.Transparent),
        radius = 600f
    ),
    shape = shape
)

/** Blur the whole screen content when an overlay is open (the blur screen). */
fun Modifier.blurScreen(enabled: Boolean, radius: Dp = 14.dp): Modifier =
    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        this.blur(radius)
    } else this

/**
 * Composable light sweep across a glass surface — the "liquid" in
 * liquid glass. Usage: `Modifier.liquidSheen()` inside composition.
 */
@Composable
fun Modifier.liquidSheen(enabled: Boolean = true, tint: Color = Color.White): Modifier {
    if (!enabled) return this
    val anim = rememberInfiniteTransition(label = "exwa-glass-sheen")
    val sweep by anim.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(3400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "exwa-glass-sheen-x"
    )
    return this.drawWithContent {
        drawContent()
        val start = Offset(size.width * sweep, -size.height * 0.2f)
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    tint.copy(alpha = 0.07f),
                    Color.Transparent
                ),
                start = start,
                end = Offset(start.x + size.width * 0.5f, size.height * 1.2f)
            )
        )
    }
}

/** Liquid glass button — the primary interactive surface of the library. */
@Composable
fun GlassButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dark: Boolean = true,
    busy: Boolean = false,
    accent: Color = MaterialTheme.colorScheme.primary
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .glassPanel(
                RoundedCornerShape(ExwaGlass.radiusPill),
                dark = dark,
                intensity = if (enabled) 1.1f else 0.7f
            )
            .edgeGlow(if (enabled) accent else Color.Transparent, RoundedCornerShape(ExwaGlass.radiusPill))
            .clip(RoundedCornerShape(ExwaGlass.radiusPill))
            .clickable(enabled = enabled && !busy, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.4.dp,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Text(
                label,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Floating glass action button. */
@Composable
fun GlassFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val dark = isSystemInDarkTheme()
    Box(
        modifier = modifier
            .size(56.dp)
            .glassPanel(CircleShape, dark = dark, intensity = 1.2f)
            .edgeGlow(MaterialTheme.colorScheme.primary, CircleShape)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/** Row-style glass chip used across pickers and theme rows. */
@Composable
fun GlassChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .glassPanel(
                RoundedCornerShape(ExwaGlass.radiusChip),
                dark = true,
                intensity = if (selected) 1.25f else 0.9f
            )
            .edgeGlow(
                if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(ExwaGlass.radiusChip)
            )
            .clip(RoundedCornerShape(ExwaGlass.radiusChip))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Bottom glass sheet host: dims the content behind it and hosts column content. */
@Composable
fun GlassSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!visible) return
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier
                .matchParentSize()
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable(onClick = onDismiss)
        )
        Column(
            Modifier
                .fillMaxWidth()
                .glassPanel(
                    RoundedCornerShape(topStart = ExwaGlass.radiusSheet, topEnd = ExwaGlass.radiusSheet),
                    dark = dark
                )
                .padding(20.dp),
            content = content
        )
    }
}

/** Hairline ring used for avatars and icon wells inside glass surfaces. */
fun Modifier.glassRing(color: Color): Modifier = this.drawBehind {
    drawCircle(
        color = color.copy(alpha = 0.4f),
        radius = size.minDimension / 2f,
        style = Stroke(width = 1.dp.toPx())
    )
}
