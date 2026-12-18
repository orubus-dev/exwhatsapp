package app.orubus.exwa.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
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
import kotlinx.coroutines.flow.first
import org.json.JSONObject

@Composable
fun StatusComposer(onDismiss: () -> Unit, prefs: ExwaPrefs? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var text by remember { mutableStateOf("") }
    val options=prefs?.options?.collectAsStateWithLifecycle(initialValue=null)?.value
    val enabled=options?.on("drafts",default=true)==true
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if(enabled && prefs!=null && text.isEmpty()) text=prefs.draftStatus.first()
        ready=enabled
    }
    LaunchedEffect(text,ready) {
        if(ready && enabled) prefs?.setStatusDraft(text)
    }
    val chunks=remember(text,options?.on("split",default=true)){
        if(options?.on("split",default=true)==true) statusChunks(text) else listOf(text)
    }
    var part by remember(chunks) {mutableStateOf(0)}
    var attachment by remember { mutableStateOf<android.net.Uri?>(null) }
    val pick=androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) {
        if(it?.scheme=="content")attachment=it
    }
    var result by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding().verticalScroll(rememberScrollState())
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
            onValueChange = { text = it.take(20000) },
            placeholder = { Text("What's on your mind?") },
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
        )

        Spacer(Modifier.height(10.dp))
        if(chunks.size>1) Row {
            androidx.compose.material3.TextButton(enabled=part>0,onClick={part--}) { Text("Previous") }
            Text("Part "+(part+1)+" / "+chunks.size)
            androidx.compose.material3.TextButton(enabled=part<chunks.lastIndex,onClick={part++}) {Text("Next")}
        }
        if(chunks.size>1) Text(chunks[part],fontSize=14.sp)
        if(options?.on("calendar",default=true)==true && text.isNotBlank())
            androidx.compose.material3.TextButton(onClick={calendar(context,"Publish status · "+text)}){Text("Remind me to post")}
        if(options?.on("statusMedia",default=true)==true){
            Row {
                androidx.compose.material3.TextButton(onClick={pick.launch(arrayOf("image/*","video/*"))}){Text(if(attachment==null)"Choose photo or video" else "Replace media")}
                if(attachment!=null)androidx.compose.material3.TextButton(onClick={attachment=null}){Text("Remove")}
            }
            if(attachment!=null)Text("The selected file goes to WhatsApp with this part of the caption. WhatsApp controls final quality. Only text is saved as a draft.")
        }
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
                        .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, chunks[part])
                        .setPackage("com.whatsapp")
                    result = try {
                        attachment?.takeIf {options?.on("statusMedia",default=true)==true}?.let {uri->
                            val type=requireNotNull(context.contentResolver.getType(uri))
                            require(type.startsWith("image/") || type.startsWith("video/"))
                            share.type=type
                            share.putExtra(android.content.Intent.EXTRA_STREAM,uri)
                            share.clipData=android.content.ClipData.newRawUri("Status",uri)
                            share.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(share)
                        "Finish in WhatsApp."
                    } catch (_: Exception) {
                        "Check WhatsApp and the selected file, then retry."
                    }
                },
                enabled = text.isNotBlank() || (attachment!=null && options?.on("statusMedia",default=true)==true),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.weight(1f)
            ) { Text("Continue") }
        }
    }
}

internal fun statusChunks(text:String):List<String> {
    if(text.length<=650) return listOf(text)
    val breaks=java.text.BreakIterator.getCharacterInstance().apply{setText(text)}
    val parts=mutableListOf<String>()
    var start=0
    while(start<text.length){
        val limit=minOf(text.length,start+650)
        val end=if(breaks.isBoundary(limit)) limit else breaks.preceding(limit).takeIf { it>start } ?: breaks.following(limit)
        parts.add(text.substring(start,end))
        start=end
    }
    return parts
}
