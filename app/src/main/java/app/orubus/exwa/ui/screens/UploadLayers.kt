package app.orubus.exwa.ui.screens

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas as LayerCanvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as Tint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import kotlin.math.*

/**
 * Typeset on a stable grid regardless of screen density, codec dimensions and preview size.
 * A text run only needs layout when its contents or style changes, never for each pointer move.
 */
internal class DecalLayout(layer: Decal) {
    private val sticker = layer.sticker
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val layout: StaticLayout?
    private val bounds: RectF
    private val backing = layer.backing
    private val factor: Float
    private val padding = 13f

    init {
        if (sticker != null) {
            layout = null
            factor = .35f / max(sticker.width, sticker.height)
            val dx = sticker.width / 2f
            val dy = sticker.height / 2f
            bounds = RectF(-dx, -dy, dx, dy)
        } else {
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = face(layer.font)
                textSize = 65f
                color = layer.color
                if (backing == 0) setShadowLayer(3f, 0f, 2f, 0x99000000.toInt())
            }
            val width = ceil(Layout.getDesiredWidth(layer.text, textPaint)).toInt().coerceIn(1,856)
            val alignment = when (layer.align) {
                0 -> Layout.Alignment.ALIGN_NORMAL
                2 -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_CENTER
            }
            // StaticLayout handles line wrapping, bidirectional text and joined emoji.
            layout = StaticLayout.Builder.obtain(layer.text, 0, layer.text.length, textPaint, width)
                .setAlignment(alignment).setIncludePad(false)
                .build()
            val dx = width / 2f + padding
            val dy = layout.height / 2f + padding
            bounds = RectF(-dx, -dy, dx, dy)
            factor = min(1f / 1024f, .88f / bounds.height())
        }
    }

    fun size(unit: Float, scale: Float): Size =
        Size(bounds.width() * factor * unit * scale, bounds.height() * factor * unit * scale)

    fun draw(canvas: Canvas, layer: Decal, width: Int, height: Int) {
        val k = min(width, height) * factor * layer.scale
        canvas.save()
        canvas.translate(width * layer.x, height * layer.y)
        canvas.rotate(layer.angle)
        canvas.scale(k, k)
        if (sticker != null) {
            canvas.drawBitmap(sticker, null, bounds, paint)
        } else {
            if (backing != 0) {
                paint.color = if (backing == 1) Color.BLACK else Color.WHITE
                canvas.drawRoundRect(bounds, padding, padding, paint)
            }
            canvas.translate(bounds.left + padding, bounds.top + padding)
            layout?.draw(canvas)
        }
        canvas.restore()
    }

    fun hit(layer: Decal, at: Offset, width: Int, height: Int, slop: Float): Boolean {
        val extent = size(min(width, height).toFloat(), layer.scale)
        val relative = (at - Offset(layer.x * width, layer.y * height)).turned(-layer.angle)
        return abs(relative.x) <= extent.width / 2 + slop && abs(relative.y) <= extent.height / 2 + slop
    }
}

private fun Offset.turned(degrees: Float): Offset {
    val radians = degrees * (PI / 180).toFloat()
    val c = cos(radians)
    val s = sin(radians)
    return Offset(x * c - y * s, x * s + y * c)
}

/** Preserve the point between the fingers even if a pinch starts away from the center. */
internal fun Decal.transformAt(
    pivot: Offset, pan: Offset, zoom: Float, rotation: Float, width: Int, height: Int
): Decal {
    if (width < 1 || height < 1 || !zoom.isFinite() || !rotation.isFinite()) return this
    val next = (scale * zoom).coerceIn(.25f, 6f)
    val relative = Offset(x * width, y * height) - pivot
    val point = pivot + pan + relative.turned(rotation) * (next / scale)
    if (!point.x.isFinite() || !point.y.isFinite()) return this
    return copy(
        x = (point.x / width).coerceIn(0f, 1f), y = (point.y / height).coerceIn(0f, 1f),
        angle = (angle + rotation) % 360f, scale = next
    )
}

@Composable
internal fun LayerControls(
    edit: UploadEdit, layouts: List<DecalLayout>, selected: Int,
    onTap: (Int) -> Unit, onBegin: (Int, UploadEdit) -> Unit,
    update: (UploadEdit) -> Unit, onMoving: (Boolean) -> Unit
) {
    val current by rememberUpdatedState(edit)
    val shapes by rememberUpdatedState(layouts)
    val tap by rememberUpdatedState(onTap)
    val begin by rememberUpdatedState(onBegin)
    val replace by rememberUpdatedState(update)
    val moving by rememberUpdatedState(onMoving)
    val selection by rememberUpdatedState(selected)
    var dragging by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().pointerInput(edit.layers.size) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val start = current
            val poses = start.layers
            val measured = shapes
            val w = size.width
            val h = size.height
            fun target(point: Offset): Int = poses.indices.reversed().firstOrNull { i ->
                measured[i].hit(poses[i], point, w, h, 10.dp.toPx())
            } ?: -1
            var index = target(down.position)
            var layer = poses.getOrNull(index)
            var multi = false
            var traveled = false
            var distance = Offset.Zero
            down.consume()
            try {
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break
                    val held = event.changes.count { it.pressed }
                    if (held == 0) {
                        if (!multi && !traveled) tap(index)
                        event.changes.forEach { it.consume() }
                        break
                    }
                    if (held >= 2 && !multi) {
                        multi = true
                        if (index < 0) {
                            val center = event.changes.filter { it.pressed }.fold(Offset.Zero) { total, change ->
                                total + change.position
                            } / held.toFloat()
                            index = target(center).takeIf { it >= 0 } ?: selection
                            layer = poses.getOrNull(index)
                        }
                    }
                    val pan = event.calculatePan()
                    distance += pan
                    if (distance.getDistance() > viewConfiguration.touchSlop) traveled = true
                    val zoom = event.calculateZoom()
                    val rotation = event.calculateRotation()
                    val continuing = dragging
                    if (!dragging && (traveled || (multi && (zoom != 1f || rotation != 0f))) && layer != null) {
                        begin(index, start)
                        dragging = true
                        moving(true)
                    }
                    val previous = layer
                    if (dragging && previous != null) {
                        val next = previous.transformAt(event.calculateCentroid(useCurrent = false),
                            if (continuing) pan else distance, zoom, rotation, w, h)
                        if (next != previous) {
                            layer = next
                            replace(start.copy(layers = poses.toMutableList().apply { set(index, next) }))
                        }
                    }
                    event.changes.forEach { it.consume() }
                } while (true)
            } finally {
                if (dragging) {
                    dragging = false
                    moving(false)
                }
            }
        }
    }) {
        val active = edit.layers.getOrNull(selected)
        if (active != null) LayerCanvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width * active.x, size.height * active.y)
            val extent = layouts[selected].size(size.minDimension, active.scale)
            val edge = Offset(extent.width / 2 + 3.dp.toPx(), extent.height / 2 + 3.dp.toPx())
            val outline = Size(edge.x * 2, edge.y * 2)
            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            if (dragging) {
                if (abs(center.x - size.width / 2) < 4.dp.toPx())
                    drawLine(Tint(0xff20d478), Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 1.dp.toPx())
                if (abs(center.y - size.height / 2) < 4.dp.toPx())
                    drawLine(Tint(0xff20d478), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            }
            rotate(active.angle, center) {
                drawRect(Tint.Black.copy(.36f), center - edge, outline, style = Stroke(2.dp.toPx()))
                drawRect(Tint.White, center - edge, outline, style = Stroke(1.dp.toPx(), pathEffect = dash))
            }
        }
    }
}
