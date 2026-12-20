package app.orubus.exwa.ui.screens

import android.content.Context
import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LooksOne
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.Uploads
import app.orubus.exwa.glass.LiquidAlertDialog
import kotlinx.coroutines.*
import org.json.JSONObject

// A media card is interoperable with photo viewers. The draft is never
// copied to the caption, filename, thumbnail or message metadata.
internal fun renderSingleUseCard(text: String): Bitmap {
    require(text.isNotBlank() && text.length <= 4096)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    val width = 1080
    val gutter = 84
    val block = (80 downTo 32 step 4).asSequence().map { size ->
        paint.textSize = size.toFloat()
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width - 2 * gutter)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.10f)
            .build()
    }.firstOrNull { it.height <= 1710 } ?: error("Text does not fit")
    val height = (block.height + 2 * gutter).coerceAtLeast(720)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply {
        drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                Color.rgb(28, 76, 90), Color.rgb(24, 27, 51), Shader.TileMode.CLAMP)
        })
        translate(gutter.toFloat(), (height - block.height) / 2f)
        block.draw(this)
    }
    return bitmap
}

internal fun stageSingleUseCard(context: Context, card: Bitmap): JSONObject {
    val payload = JSONObject().put("kind", "image").put("once", true)
        .put("mime", "image/jpeg").put("name", "Card.jpg")
    val file = Uploads.fresh(context, payload)
    try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        java.security.DigestOutputStream(file.outputStream(), digest).use {
            check(card.compress(Bitmap.CompressFormat.JPEG, 96, it))
        }
        Uploads.checkRoom(file, file.length())
        return payload.put("stagedHash", java.math.BigInteger(1, digest.digest()).toString(16).padStart(64, '0'))
    } catch (e: Throwable) {
        file.delete()
        throw e
    }
}

@Composable
internal fun SingleUseCard(text: String, sending: Boolean, close: () -> Unit, send: (Bitmap) -> Unit) {
    var preview by remember(text) { mutableStateOf<Bitmap?>(null) }
    var overflow by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text) {
        try { preview = withContext(Dispatchers.Default) { renderSingleUseCard(text) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { overflow = true }
    }
    LiquidAlertDialog(
        onDismissRequest = { if (!sending) close() },
        icon = { Icon(Icons.Filled.LooksOne, null) },
        title = { Text("Send as a view-once photo?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val card = preview
                when {
                    overflow -> Text("Shorten this message to fit on one photo.")
                    card == null -> CircularProgressIndicator()
                    else -> {
                        Image(card.asImageBitmap(), "Text card preview",
                            Modifier.fillMaxWidth().heightIn(max = 230.dp))
                        Text("Your text becomes a picture. The recipient can open it once.")
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !sending && preview != null, onClick = { preview?.let(send) }) {
            Text(if (sending) "Preparing…" else "Send once")
        } },
        dismissButton = { TextButton(enabled = !sending, onClick = close) { Text("Cancel") } }
    )
}
