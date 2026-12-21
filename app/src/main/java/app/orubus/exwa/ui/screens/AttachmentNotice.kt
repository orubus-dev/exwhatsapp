package app.orubus.exwa.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.Message
import app.orubus.exwa.glass.LiquidAlertDialog

// LIDs are opaque. Only use the associated phone number from the account's
// chat record. Never pass a message ID, text, or media to another app.
internal fun noticeChatIntent(chat: String, phone: String?): Intent? {
    val resolved = HistoryReader.number(chat)
        ?: phone?.takeIf { chat.endsWith("@lid") }
        ?: return null
    val digits = resolved.removePrefix("+")
    if (digits.length !in 7..15 || digits.first() == '0' || !digits.all { it in '0'..'9' }) return null
    val uri = Uri.Builder().scheme("whatsapp").authority("send")
        .appendQueryParameter("phone", digits).build()
    return Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp")
}

private fun launcher(ctx: Context) = ctx.packageManager.getLaunchIntentForPackage("com.whatsapp")

@Composable
internal fun AttachmentNotice(item: Message, phone: String?, dismiss: () -> Unit, open: () -> Unit) {
    val ctx = LocalContext.current
    val ready = item.canOpenProtected()
    val direct = remember(item.chatId, phone) {
        noticeChatIntent(item.chatId, phone)?.takeIf { it.resolveActivity(ctx.packageManager) != null }
    }
    val target = direct ?: remember(ctx) { launcher(ctx) }
    var failed by androidx.compose.runtime.remember(item.id) { androidx.compose.runtime.mutableStateOf(false) }
    LiquidAlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (ready) "Ready to open" else "View once") },
        text = {
            Text(when {
                ready -> "The attachment has arrived in EXWA. You can open it once."
                failed || target == null -> "Only a notice reached EXWA. Open the original chat on your primary phone to view this message."
                direct != null -> "Only a notice reached EXWA. Open this chat in WhatsApp with the receiving account selected, then tap the attachment there."
                else -> "Only a notice reached EXWA. Find this chat in WhatsApp on your primary phone to open the attachment."
            })
        },
        dismissButton = { if (ready || (target != null && !failed)) TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = {
            when {
                ready -> TextButton(onClick = open) { Text("Open once") }
                failed || target == null -> TextButton(onClick = dismiss) { Text("Close") }
                else -> TextButton(onClick = {
                    try {
                        ctx.startActivity(target)
                        dismiss()
                    } catch (_: android.content.ActivityNotFoundException) {
                        failed = true
                    } catch (_: SecurityException) {
                        failed = true
                    }
                }) { Text("Open in WhatsApp") }
            }
        }
    )
}
