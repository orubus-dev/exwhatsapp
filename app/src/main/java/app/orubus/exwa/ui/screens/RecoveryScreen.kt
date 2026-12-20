package app.orubus.exwa.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.engine.CrashNet
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.exwaActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

// No disk cleanup or session reset. A healthy engine handles reconnect idempotently.
internal suspend fun refreshSession(ctx:Context,plain:Boolean):Boolean = withContext(Dispatchers.IO) {
    val prefs=ExwaPrefs(ctx)
    if(plain) prefs.setUiMode("material")
    if(!prefs.linked.first())return@withContext true
    ExEngineService.start(ctx)
    try {
        withTimeoutOrNull(6000) { CoreBus.request("session.reconnect").optBoolean("ok") } == true
    } catch(e:Exception) {
        currentCoroutineContext().ensureActive()
        CrashNet.recordFailure("Reconnect",e)
        false
    }
}

@Composable
fun RecoveryScreen(back:(()->Unit)?=null) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val log by produceState<String?>(null) {
        value=withContext(Dispatchers.IO){CrashNet.report()}
    }
    fun refresh(plain:Boolean) {
        if(refreshing)return
        refreshing=true
        scope.launch {
            try {
                val activity=requireNotNull(ctx.exwaActivity())
                val requested=refreshSession(ctx.applicationContext,plain)
                ensureActive()
                if(!requested) android.widget.Toast.makeText(ctx,"Engine is still starting. Reconnection will retry.",android.widget.Toast.LENGTH_LONG).show()
                CrashNet.retryStartup()
                activity.recreate()
            } catch(e:Exception) {
                ensureActive()
                CrashNet.recordFailure("Refresh",e)
                notice="Refresh failed. Close and reopen EXWA. Your data is still here."
                refreshing=false
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)) {
            if(back!=null)TextButton(enabled=!refreshing,onClick=back){Text("Back")}
            Text(if(back==null)"Recover EXWA" else "Diagnostics and refresh",style=MaterialTheme.typography.headlineMedium)
            Text("Reload the app and reconnect this account. Your linked accounts, chats, files and settings stay on this device.")
            Button({refresh(false)},Modifier.fillMaxWidth(),enabled=!refreshing){
                Text(if(refreshing)"Refreshing…" else "Refresh EXWA")
            }
            if(back==null)OutlinedButton({refresh(true)},Modifier.fillMaxWidth(),enabled=!refreshing){
                Text("Switch to Material and refresh")
            }
            if(notice.isNotBlank())Text(notice)
            HorizontalDivider()
            Text("Diagnostic report",style=MaterialTheme.typography.titleMedium)
            val report=log
            if(report==null)Text("No report available.") else {
                Text("Review the report before sharing. It can include device details and file paths.")
                Row {
                    TextButton({
                        notice=runCatching {
                            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("EXWA diagnostics",report))
                            "Report copied"
                        }.getOrDefault("Couldn’t copy the report.")
                    }){Text("Copy")}
                    TextButton({
                        runCatching {
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type="text/plain"
                                putExtra(Intent.EXTRA_TEXT,report)
                            },"Share diagnostics"))
                        }.onFailure { notice="No sharing app available." }
                    }){Text("Share")}
                }
                SelectionContainer {Text(report,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)}
            }
        }
    }
}
