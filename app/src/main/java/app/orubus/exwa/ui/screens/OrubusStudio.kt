package app.orubus.exwa.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.features.LocalMotion
import app.orubus.exwa.ui.theme.LocalPal
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The clock belongs to the visible placeholder. No background ticker or fake percentage.
@Composable
private fun studioPhase(period: Int): State<Float> {
    if (!LocalMotion.current) return remember { mutableFloatStateOf(.15f) }
    return rememberInfiniteTransition(label = "Orubus studio").animateFloat(
        0f, (PI * 2).toFloat(),
        infiniteRepeatable(tween(period, easing = LinearEasing)),
        label = "Flow")
}

@Composable
internal fun OrubusWaiting(task: AiTask) {
    val phase = studioPhase(if (task == AiTask.Create) 6500 else 1450)
    val palette = LocalPal.current
    val accent = MaterialTheme.colorScheme.primary
    if (task != AiTask.Create) {
        val label = when (task) {
            AiTask.See -> "Looking at your photo"
            AiTask.Web -> "Searching"
            else -> "Thinking"
        }
        Row(Modifier.heightIn(min = 44.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = palette.textDim, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(10.dp))
            Canvas(Modifier.size(32.dp, 22.dp)) {
                repeat(3) { i ->
                    val wave = .5f + .5f * sin(phase.value - i * 1.2f)
                    drawCircle(accent.copy(alpha = .44f + .56f * wave), 2.5.dp.toPx(),
                        Offset((4 + i * 9).dp.toPx(), center.y + (2f - 4f * wave).dp.toPx()))
                }
            }
        }
        return
    }

    val frame = RoundedCornerShape(24.dp)
    val violet = Color(0xffae92ff)
    val sea = Color(0xff72f2e3)
    val glow = remember(accent) { listOf(lerp(accent, sea, .45f), violet, sea) }
    Box(Modifier.widthIn(max = 390.dp).fillMaxWidth().aspectRatio(1.37f)
        .clip(frame).background(Color(0xff10121e)).semantics {
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val angle = phase.value
            val w = size.width
            val h = size.height
            for ((i, tint) in glow.withIndex()) {
                val t = angle + i * 2.094f
                val position = Offset(w * (.5f + .41f * cos(t)), h * (.45f + .32f * sin(t * 2f)))
                drawRect(Brush.radialGradient(listOf(tint.copy(alpha = .48f), Color.Transparent),
                    position, w * .71f))
            }
            // Interlacing parametric waves, drawn without a blur buffer.
            val brush = Brush.horizontalGradient(listOf(violet, Color.White, sea))
            val path = Path()
            repeat(29) { line ->
                val q = line / 28f
                val y = h * (.17f + .48f * q)
                val crest = sin(angle + q * 2.7f)
                val offset = cos(angle * 2f - q * 2.4f)
                path.reset()
                path.moveTo(-w * .04f, y)
                path.cubicTo(w * .36f, y + h * .44f * crest,
                    w * .54f, h * (.45f + .4f * offset), w * 1.06f, h * (.67f - q * .52f))
                drawPath(path, brush, alpha = .1f + .4f * sin(q * PI.toFloat()),
                    style = Stroke(width = .75.dp.toPx()))
            }
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0xdf080a14)), h * .53f, h))
        }
        Row(Modifier.align(Alignment.BottomStart).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp), tint = Color.White)
            Spacer(Modifier.width(10.dp))
            Text("Creating image", color = Color.White, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
internal fun OrubusWelcome(
    initial: Boolean,
    enabled: Boolean,
    plugin: Boolean,
    draw: () -> Unit,
    see: () -> Unit,
    search: () -> Unit,
    voice: () -> Unit
) {
    val palette = LocalPal.current
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(when {
            !enabled -> "Orubus is off"
            initial -> "Review before sharing"
            else -> "What’s on your mind?"
        }, color = palette.text, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold,
            fontSize = 28.sp, lineHeight = 35.sp, letterSpacing = (-.75).sp)
        if (initial && enabled) {
            Text("Edit your excerpt before sending.", Modifier.padding(top = 8.dp),
                color = palette.textDim, textAlign = TextAlign.Center)
        }
        if (!plugin || !enabled || initial) return@Column
        Spacer(Modifier.height(26.dp))
        @Composable
        fun choice(title: String, icon: ImageVector, color: Color, action: () -> Unit) {
            val shape = RoundedCornerShape(18.dp)
            Row(Modifier.fillMaxWidth().clip(shape).background(palette.surfaceHi.copy(alpha = .54f))
                .border(1.dp, palette.text.copy(alpha = .07f), shape).clickable(onClick = action)
                .heightIn(min = 62.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(21.dp), tint = color)
                Spacer(Modifier.width(10.dp))
                Text(title, color = palette.text, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
            }
        }
        BoxWithConstraints(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
            val wide = maxWidth >= 300.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.25f
            @Composable
            fun pair(left: @Composable () -> Unit, right: @Composable () -> Unit) {
                if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { left() }
                    Box(Modifier.weight(1f)) { right() }
                } else { left(); right() }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                pair({
                    choice("Create image", Icons.Outlined.Palette,
                        if (palette.dark) Color(0xffc6a9ff) else Color(0xff7546c4), draw)
                }, {
                    choice("Ask about photo", Icons.Outlined.Image,
                        if (palette.dark) Color(0xff80decb) else Color(0xff067a66), see)
                })
                pair({
                    choice("Voice chat", Icons.Outlined.GraphicEq, MaterialTheme.colorScheme.primary, voice)
                }, {
                    choice("Search web", Icons.Outlined.Language,
                        if (palette.dark) Color(0xffffbb79) else Color(0xffac580a), search)
                })
            }
        }
    }
}
