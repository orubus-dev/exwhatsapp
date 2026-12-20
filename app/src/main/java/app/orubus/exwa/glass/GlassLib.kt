package app.orubus.exwa.glass

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.remember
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
import app.orubus.ui.glass.GlassStyle
import app.orubus.ui.motion.pressScale

/**
 * ═══════════════════════════════════════════════════════════════════════
 *  ExwaGlass — exwa's face of the Orubus UI graphics library.
 *
 *  The engine lives in `com.github.orubus-dev:orubus-ui` (AGSL liquid
 *  glass: real backdrop blur, edge refraction, specular rim, flowing
 *  wobble). This layer keeps exwa's public API stable while every surface
 *  renders through the shared library. Same contract as always: screens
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
 * The core glass surface — now REAL liquid glass through the Orubus UI
 * engine: backdrop blur + edge refraction + specular rim + flowing wobble,
 * degrading to the classic drawn frost below Android 12/13.
 * `intensity` scales the specular strength and frost.
 */
@Composable
fun Modifier.glassPanel(
    shape: Shape,
    dark: Boolean = true,
    intensity: Float = 1.0f,
    blur: Dp = 8.dp,
    edgeWidth: Dp = 12.dp,
    distort: Dp = 8.dp
): Modifier {
    val style = GlassStyle(
        blur = blur,
        // the refraction band at the rim where the backdrop is
        // bent by the circle-map refraction curve, channels split by
        // dispersion, specular rim wrapped on the true SDF — this is the
        // "liquid" in liquid glass
        edgeWidth = edgeWidth,
        distort = distort,
        flow = 1.2.dp,
        dispersion = 0.45f,
        depth = 0.20f,
        spec = intensity * 1.15f,
        sat = 1.18f,
        tint = if (dark) Color.White.copy(alpha = 0.09f * intensity)
               else Color.White.copy(alpha = 0.23f * intensity),
        fallbackAlpha = if (dark) 0.13f * intensity else 0.55f * intensity,
        corner = ExwaGlass.radiusPanel
    )
    return this.exwaLiquidGlass(shape, style, enabled = true, dark = dark)
}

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
    if (enabled && BuildCompat.renderEffect) {
        this.blur(radius)
    } else this

private object BuildCompat {
    val renderEffect: Boolean
        get() = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
}

/**
 * Composable light sweep across a glass surface — kept for non-glass
 * accents; the liquid glass shader has its own travelling sheen built in.
 */
@Composable
fun Modifier.liquidSheen(enabled: Boolean = true, tint: Color = Color.White): Modifier {
    if (!enabled) return this
    // The setup preview illustrates the effect once. Reading animation state
    // during drawing avoids recomposing the wizard on every frame.
    val sweep = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(-0.6f) }
    androidx.compose.runtime.LaunchedEffect(sweep) {
        sweep.animateTo(1.6f,tween(1400,easing=LinearEasing))
    }
    return this.drawWithContent {
        drawContent()
        val start = Offset(size.width * sweep.value, -size.height * 0.2f)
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

/** Liquid glass button — the primary interactive surface of the app. */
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
    val ics = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(ics, scaleDown = 0.97f)
            .glassPanel(
                RoundedCornerShape(ExwaGlass.radiusPill),
                dark = dark,
                intensity = if (enabled) 1.1f else 0.7f
            )
            .background(if (enabled && !LocalLiquidMode.current) accent.copy(alpha = 0.78f) else Color.Transparent,
                RoundedCornerShape(ExwaGlass.radiusPill))
            .edgeGlow(if (enabled) accent else Color.Transparent, RoundedCornerShape(ExwaGlass.radiusPill))
            .clip(RoundedCornerShape(ExwaGlass.radiusPill))
            .clickable(
                interactionSource = ics,
                indication = null,
                enabled = enabled && !busy,
                onClick = onClick
            )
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
                color = if (enabled && LocalLiquidMode.current) MaterialTheme.colorScheme.onSurface
                        else if (enabled) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Floating glass action button — Orubus Fab with exwa sizing. */
@Composable
fun GlassFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val dark = isSystemInDarkTheme()
    val ics = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(56.dp)
            .pressScale(ics, scaleDown = 0.94f)
            .glassPanel(CircleShape, dark = dark, intensity = 1.2f)
            .edgeGlow(MaterialTheme.colorScheme.primary, CircleShape)
            .clip(CircleShape)
            .clickable(interactionSource = ics, indication = null, onClick = onClick),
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
