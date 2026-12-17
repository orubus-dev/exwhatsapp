package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.ExwaPrefs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.ui.glass.glassPanel
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun StatusComposer(onDismiss: () -> Unit, prefs: ExwaPrefs? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var text by remember { mutableStateOf("") }
    // snapshot: restore + save the draft while the composer is alive
    val savedDraft = prefs?.draftStatus?.collectAsStateWithLifecycle(initialValue = "")?.value ?: ""
    LaunchedEffect(savedDraft) { if (text.isEmpty() && savedDraft.isNotBlank()) text = savedDraft }
    LaunchedEffect(text) {
        if (prefs != null && text.isNotEmpty()) {
            kotlinx.coroutines.delay(300)
            prefs.setStatusDraft(text)
        }
    }
    var result by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .padding(18.dp)
            .glassPanel(RoundedCornerShape(28.dp), dark = true)
            .padding(20.dp)
    ) {
        Text(
            "New status",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text("What's on your mind?") },
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
        )

        Spacer(Modifier.height(10.dp))
        Text("Choose My status in WhatsApp, check your audience and confirm there.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        result?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }

        Spacer(Modifier.height(16.dp))
        Row {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.weight(1f)
            ) { Text("Cancel", color = MaterialTheme.colorScheme.onBackground) }
            Spacer(Modifier.size(10.dp))
            Button(
                onClick = {
                    val share = android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
                        .setPackage("com.whatsapp")
                    result = try {
                        context.startActivity(share)
                        "Finish in WhatsApp. Your draft stays here."
                    } catch (_: android.content.ActivityNotFoundException) {
                        "Install WhatsApp to share this status."
                    }
                },
                enabled = text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.weight(1f)
            ) { Text("Continue") }
        }
    }
}
