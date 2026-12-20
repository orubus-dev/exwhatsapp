package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.orubus.exwa.Accounts

private const val home="https://duck.ai/"
internal fun duckTrusted(uri:Uri):Boolean=uri.scheme=="https" &&
    uri.encodedAuthority in setOf("duck.ai","duckduckgo.com","www.duckduckgo.com")

// Each account's Activity runs in a separate process. Chromium must never
// open another account's profile, even if initialisation has already failed.
internal object DuckProfile{
    val ready by lazy {
        Build.VERSION.SDK_INT>=28 && runCatching {
            WebView.setDataDirectorySuffix("duck_slot_"+Accounts.slot)
        }.isSuccess
    }
}

// Activate only the visible voice-chat control on the trusted provider page.
// Never accept a permission, submit a prompt or start dictation from this script.
internal const val START_DUCK_VOICE="""(() => {
  if (!['https://duck.ai','https://duckduckgo.com','https://www.duckduckgo.com'].includes(location.origin)) return false;
  const buttons = Array.from(document.querySelectorAll('button')).filter(b => {
    const label = (b.getAttribute('aria-label') || b.title || b.innerText || '').trim();
    return /^(?:start |open |enter |use |switch to )?(?:a )?voice (?:chat|mode)(?: with Duck\.ai)?[. !]*$/i.test(label) &&
      !b.disabled && b.getAttribute('aria-disabled')!=='true' && b.getBoundingClientRect().width>0;
  });
  if(buttons.length!==1) return false;
  buttons[0].click();
  return true;
})()"""

@Composable
internal fun DuckPage(draft:String,voiceCall:Boolean=false,endCall:()->Unit={},onVoiceStep:(String)->Unit={},change:(String)->Unit){
    val context=LocalContext.current
    var opened by remember(voiceCall){mutableStateOf(voiceCall)}
    fun close(){ if(voiceCall)endCall() else opened=false }
    val external=LocalUriHandler.current
    fun browser(){runCatching{external.openUri(home)}.onFailure{context.notice("Browser unavailable")}}
    if(!opened){
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(15.dp)){
            Spacer(Modifier.height(16.dp))
            CompanionFace(Modifier.size(104.dp))
            Text(if(draft.isBlank())"Chat with Duck.ai" else "Review your draft",style=MaterialTheme.typography.headlineSmall)
            if(draft.isNotBlank()){
                OutlinedTextField(draft,{change(it.take(4000))},Modifier.fillMaxWidth(),maxLines=6)
                Text("Copy only the details you want to paste into Duck.ai.")
                OutlinedButton(onClick={
                    val clip=ClipData.newPlainText("Draft",draft)
                    clip.description.extras=android.os.PersistableBundle().apply{putBoolean("android.content.extra.IS_SENSITIVE",true)}
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                    context.notice("Draft copied")
                }){Text("Copy draft")}
            }else Text("Use Duck.ai directly on this phone. Choose New Image or voice mode there when available.",
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick={opened=true}){Text("Open Duck.ai")}
        }
        return
    }
    var reload by remember{mutableIntStateOf(0)}
    var loading by remember(reload){mutableStateOf(true)}
    var failed by remember(reload){mutableStateOf(false)}
    var slow by remember(reload){mutableStateOf(false)}
    LaunchedEffect(reload,loading){
        slow=false
        if(loading){
            kotlinx.coroutines.delay(15000)
            slow=true
        }
    }
    var pending by remember{mutableStateOf<PermissionRequest?>(null)}
    var mic by remember(reload){mutableStateOf(false)}
    var started by remember(reload){mutableStateOf(false)}
    var manual by remember(reload){mutableStateOf(false)}
    var onboarding by remember(reload){mutableStateOf(false)}
    var resumed by remember{mutableStateOf(true)}
    var permissionGranted by remember{mutableStateOf(false)}
    var linkedView by remember{mutableStateOf<WebView?>(null)}
    fun decide(allow:Boolean){
        val request=pending?:return
        pending=null
        permissionGranted=false
        val current=linkedView?.url?.let(Uri::parse)
        if(allow && resumed && current!=null && duckTrusted(current) && duckTrusted(request.origin) && request.origin.encodedAuthority==current.encodedAuthority){
            mic=true
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        }else {
            request.deny()
            manual=true
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        if(granted && !resumed && pending!=null)permissionGranted=true else decide(granted)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){resumed=true;linkedView?.onResume();if(permissionGranted)decide(true)}
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE){resumed=false;linkedView?.onPause()}
    LifecycleEventEffect(Lifecycle.Event.ON_STOP){decide(false);if(mic || voiceCall){mic=false;close()}}
    BackHandler{
        val v=linkedView
        if(!voiceCall && !mic && v!=null && v.canGoBack())v.goBack() else close()
    }
    if(pending!=null)AlertDialog(onDismissRequest={decide(false)},title={Text("Voice chat")},
        text={Text("Allow Duck.ai to use your microphone during this session?")},
        confirmButton={TextButton(onClick={
            if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)decide(true)
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        }){Text("Allow")}},dismissButton={TextButton(onClick={decide(false)}){Text("Cancel")}})
    val view=remember(reload){
        if(!DuckProfile.ready)null else runCatching{WebView(context)}.getOrNull()
    }
    if(view==null || failed){
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("Duck.ai couldn’t load in this window.")
            OutlinedButton(onClick={reload++}){Text("Retry")}
            TextButton(onClick={browser()}){Text("Open Duck.ai in browser")}
        }
        return
    }
    LaunchedEffect(view,voiceCall,loading,resumed){
        if(!voiceCall || !resumed || loading || started || manual)return@LaunchedEffect
        repeat(18){
            if(!resumed || started || pending!=null || linkedView!==view)return@LaunchedEffect
            val uri=view.url?.let(Uri::parse)
            if(uri!=null && duckTrusted(uri)){
                val action=kotlinx.coroutines.CompletableDeferred<Boolean>()
                view.evaluateJavascript(START_DUCK_VOICE){action.complete(it=="true")}
                if(kotlinx.coroutines.withTimeoutOrNull(1200L){action.await()}==true){
                    started=true
                    onVoiceStep("activated")
                    return@LaunchedEffect
                }
            }
            kotlinx.coroutines.delay(450)
        }
        manual=true
    }
    LaunchedEffect(view,started,resumed,mic,loading){
        if(!voiceCall || !resumed || !started || loading || mic)return@LaunchedEffect
        repeat(30){
            kotlinx.coroutines.delay(1000)
            val uri=view.url?.let(Uri::parse)
            if(uri==null || !duckTrusted(uri) || linkedView!==view)return@LaunchedEffect
            val visible=kotlinx.coroutines.CompletableDeferred<Boolean>()
            view.evaluateJavascript("""Array.from(document.querySelectorAll("button")).some(b=>
                b.getBoundingClientRect().width>0 && /agree and continue|agree & continue|^agree$/i.test(b.innerText.trim()))"""){
                visible.complete(it=="true")
            }
            val previous=onboarding
            onboarding=kotlinx.coroutines.withTimeoutOrNull(1000L){visible.await()}==true
            if(!previous && onboarding)onVoiceStep("consent")
            if(previous && !onboarding)return@LaunchedEffect
        }
    }
    DisposableEffect(view){
        linkedView=view
        onDispose{
            decide(false)
            linkedView=null
            view.stopLoading()
            view.webChromeClient=null
            view.webViewClient=WebViewClient()
            view.destroy()
        }
    }
    Column(Modifier.fillMaxSize()){
        if(voiceCall && !loading && !mic && pending==null){
            Text(when{
                manual->"Choose Voice chat below to start."
                onboarding->"Review Duck.ai’s terms below to start voice chat."
                started->"Continue in the voice panel below."
                else->"Opening voice chat…"
            },Modifier.padding(horizontal=16.dp,vertical=6.dp),style=MaterialTheme.typography.bodySmall)
        }
        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(loading && slow && !mic){
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                Text("Duck.ai is still connecting",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={decide(false);reload++}){Text("Retry")}
            }
        }
        key(view){AndroidView(modifier=Modifier.weight(1f).fillMaxWidth(),factory={
            view.apply{
                settings.apply{
                    javaScriptEnabled=true
                    mediaPlaybackRequiresUserGesture=!voiceCall
                    domStorageEnabled=true
                    allowContentAccess=false
                    allowFileAccess=false
                    setGeolocationEnabled(false)
                    mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(this,false)
                webViewClient=object:WebViewClient(){
                    override fun shouldOverrideUrlLoading(v:WebView,req:WebResourceRequest):Boolean=
                        req.isForMainFrame && !duckTrusted(req.url)
                    override fun onPageStarted(v:WebView,url:String,icon:android.graphics.Bitmap?){
                        if(!duckTrusted(Uri.parse(url))){v.stopLoading();failed=true}
                        if(mic){v.stopLoading();close();return}
                        loading=true
                    }
                    override fun onPageFinished(v:WebView,url:String){loading=false}
                    override fun onReceivedError(v:WebView,req:WebResourceRequest,e:WebResourceError){
                        if(req.isForMainFrame)failed=true
                    }
                    override fun onRenderProcessGone(v:WebView,detail:RenderProcessGoneDetail):Boolean{
                        pending=null
                        mic=false
                        permissionGranted=false
                        failed=true
                        return true
                    }
                }
                webChromeClient=object:WebChromeClient(){
                    override fun onPermissionRequest(request:PermissionRequest){
                        if(resumed && pending==null && duckTrusted(request.origin) &&
                            request.resources.toList()==listOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)){
                            pending=request
                            if(voiceCall)onVoiceStep("permission")
                        }
                        else request.deny()
                    }
                    override fun onPermissionRequestCanceled(request:PermissionRequest){if(pending===request){pending=null;permissionGranted=false}}
                }
                loadUrl(home)
            }
        })}
    }
}
