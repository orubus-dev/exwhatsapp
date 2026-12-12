package app.orubus.exwa.ui.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.icons.Icons
import androidx.compose.material3.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * exwa liquid-glass engine.
 *
 * Panels are layered: translucent vertical gradient + top-left sheen +
 * hairline border with a bright leading edge. On API 31+ Modifier.blur
 * (RenderEffect) is available for backdrop-style blur of screen content
 * when overlays open.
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
                Color.White.copy(alpha = (if (dark) 0.10f else 0.65f) * intensity),
                Color.White.copy(alpha = (if (dark) 0.055f else 0.5f) * intensity)
            )
        )
    )
    .drawWithContent {
        drawContent()
        // top sheen
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.10f * intensity),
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
                Color.White.copy(alpha = (if (dark) 0.35f else 0.9f) * intensity),
                Color.White.copy(alpha = (if (dark) 0.08f else 0.4f) * intensity)
            )
        ),
        shape = shape
    )

fun Modifier.edgeGlow(color: Color, shape: Shape): Modifier = this.border(
    width = 1.dp,
    brush = Brush.radialGradient(
        listOf(color.copy(alpha = 0.55f), Color.Transparent),
        radius = 600f
    ),
    shape = shape
)

/** Blur the whole screen content when an overlay is open (the "blur screen" effect). */
fun Modifier.blurScreen(enabled: Boolean): Modifier =
    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        this.blur(14.dp)
    } else this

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
