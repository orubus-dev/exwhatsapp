package app.orubus.exwa.ui.screens

import android.content.Intent
import app.orubus.exwa.glass.LocalLiquidMode
import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu
import app.orubus.exwa.glass.liquidLens
import app.orubus.exwa.glass.liquidTint
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import app.orubus.exwa.ui.theme.LocalPal
import android.speech.RecognizerIntent
import kotlinx.coroutines.flow.first

@Composable internal fun orubusSurface()=LocalPal.current.surfaceHi
@Composable internal fun orubusCanvas()=LocalPal.current.bg

// The background is drawn below the conversation. Keep the middle quiet for
// reading, with restrained light around the header and the input controls.
@Composable
internal fun Modifier.orubusBackdrop(canvas:Color):Modifier {
    if(!LocalLiquidMode.current)return background(canvas)
    val dark=LocalPal.current.dark
    val accent=MaterialTheme.colorScheme.primary
    return drawWithCache {
        val radius=size.minDimension.coerceAtLeast(1f)
        val header=Brush.radialGradient(
            listOf(accent.copy(if(dark).11f else .06f),Color.Transparent),
            Offset(size.width*.92f,0f),radius*.76f)
        val lower=Brush.radialGradient(
            listOf(accent.copy(if(dark).09f else .025f),Color.Transparent),
            Offset(size.width*.16f,size.height),radius*.70f)
        onDrawBehind { drawRect(canvas);drawRect(header);drawRect(lower) }
    }
}

@Composable
internal fun Modifier.orubusPanel(shape:Shape):Modifier {
    val surface=orubusSurface()
    return liquidLens(shape,surface).background(liquidTint(surface),shape)
}

internal fun android.content.Context.shareOrubus(text:String){
    if(text.length>90000){notice("This chat is too long to share together. Share individual replies.");return}
    runCatching{
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply{
            type="text/plain";putExtra(Intent.EXTRA_TEXT,text)
        },"Share a copy"))
    }.onFailure{notice("Couldn’t open the sharing menu.")}
}

@Composable
internal fun DictatePrompt(enabled:Boolean,append:(String)->Unit){
    val ctx=LocalContext.current
    val result=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){response->
        if(response.resultCode==android.app.Activity.RESULT_OK)
            response.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(append)
    }
    IconButton(onClick={
        runCatching{
            result.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply{
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
            })
        }.onFailure{ctx.notice("Dictation is unavailable on this device.")}
    },enabled=enabled,modifier=Modifier.size(42.dp)){
        Icon(Icons.Outlined.Mic,"Dictate a draft",Modifier.size(25.dp))
    }
}

@Composable
internal fun OrubusMenu(text:String,mine:Boolean,time:Long,close:()->Unit,retry:(()->Unit)?,ask:((String)->Unit)?){
    val ctx=LocalContext.current
    val clipboard=LocalClipboardManager.current
    val pal=LocalPal.current
    var select by remember{mutableStateOf(false)}
    if(select){
        Dialog(onDismissRequest=close){
            Column(Modifier.orubusPanel(app.orubus.exwa.glass.Squircle(24.dp)).padding(18.dp)){
                var field by remember{mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(text))}
                androidx.compose.foundation.text.BasicTextField(field,{field=it},readOnly=true,
                    textStyle=MaterialTheme.typography.bodyLarge.copy(color=pal.text),
                    modifier=Modifier.fillMaxWidth().heightIn(max=340.dp).verticalScroll(rememberScrollState()))
                val chosen=if(field.selection.collapsed)text else text.substring(field.selection.min,field.selection.max)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
                    if(ask!=null)TextButton({ask(chosen);close()}){Text("Ask Orubus")}
                    TextButton({clipboard.setText(AnnotatedString(chosen));close()}){Text("Copy")}
                    TextButton({field=field.copy(selection=androidx.compose.ui.text.TextRange(0,text.length))}){Text("Select all")}
                }
            }
        }
        return
    }
    DropdownMenu(expanded=true,onDismissRequest=close,shape=RoundedCornerShape(23.dp),containerColor=orubusSurface(),
        modifier=Modifier.widthIn(min=202.dp)){
        if(time>0)Text((if(android.text.format.DateUtils.isToday(time))"Today" else
                android.text.format.DateFormat.getMediumDateFormat(ctx).format(java.util.Date(time)))+
                ", "+android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(time)),
            Modifier.padding(horizontal=20.dp,vertical=9.dp),color=pal.textDim)
        DropdownMenuItem(text={Text("Copy")},leadingIcon={Icon(Icons.Outlined.ContentCopy,null)},
            onClick={clipboard.setText(AnnotatedString(text));close()})
        DropdownMenuItem(text={Text("Select text")},leadingIcon={Icon(Icons.Outlined.Article,null)},onClick={select=true})
        DropdownMenuItem(text={Text(if(mine)"Share prompt" else "Share reply")},leadingIcon={Icon(Icons.Outlined.Share,null)},
            onClick={close();ctx.shareOrubus(text)})
        if(retry!=null)DropdownMenuItem(text={Text("Regenerate")},leadingIcon={Icon(Icons.Outlined.Refresh,null)},onClick={close();retry()})
    }
}

@Composable
internal fun ResponseActions(text:String,more:()->Unit,voice:(()->Unit)?){
    val ctx=LocalContext.current
    val clipboard=LocalClipboardManager.current
    val pal=LocalPal.current
    var vote by remember(text){mutableIntStateOf(0)}
    @Composable fun action(icon:ImageVector,label:String,selected:Boolean=false,run:()->Unit){
        Box(Modifier.size(48.dp).clip(CircleShape)
            .background(if(selected)MaterialTheme.colorScheme.primary.copy(.13f) else Color.Transparent)
            .clickable(onClickLabel=label,onClick=run),
            contentAlignment=Alignment.Center){
            Icon(icon,label,Modifier.size(19.dp),tint=if(selected)MaterialTheme.colorScheme.primary else pal.textDim)
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
        action(Icons.Outlined.ContentCopy,"Copy response"){clipboard.setText(AnnotatedString(text))}
        action(if(vote==1)Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,"Helpful",vote==1){vote=if(vote==1)0 else 1}
        action(if(vote== -1)Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,"Unhelpful",vote== -1){vote=if(vote== -1)0 else -1}
        if(voice!=null)action(Icons.Outlined.VolumeUp,"Read with Orubus Voice",run=voice)
        action(Icons.Outlined.Share,"Share reply"){ctx.shareOrubus(text)}
        action(Icons.Outlined.MoreVert,"Response options",run=more)
    }
}

// Commands resolve locally against the current account's public conversations only.
// The user picks a row even when just one looks like a match.
@Composable
internal fun ReviewConversation(
    action: LocalCommand.Conversation,
    chats: List<app.orubus.exwa.data.Chat>,
    prefs: app.orubus.exwa.data.ExwaPrefs,
    close: () -> Unit,
    open: (String, Pair<String,String>?) -> Unit
) {
    val matches=remember(chats,action) {
        chats.mapNotNull { c ->
            val rank=LocalCommand.score(c.name,action)
            if(rank>0) rank to c else null
        }.sortedByDescending { it.first }.map { it.second }
    }
    var selected by remember(action){mutableStateOf<String?>(null)}
    val chat=matches.firstOrNull { it.id==selected }
    var text by remember(action,chat?.id){mutableStateOf(action.body)}
    var quote by remember(action,chat?.id){mutableStateOf<app.orubus.exwa.data.Message?>(null)}
    var problem by remember(action,chat?.id){mutableStateOf<String?>(null)}
    val ctx=LocalContext.current.applicationContext
    val options by prefs.options.collectAsState(initial=null)
    val hidden by prefs.hiddenPreviews.collectAsState(initial=true)
    val preview=!hidden && chat?.let{options?.on("previews",it.id)==false && options?.concealed(it.id)==false}==true
    LaunchedEffect(action,chat?.id,preview) {
        quote=null
        problem=null
        if(chat==null || !action.reply || !preview)return@LaunchedEffect
        try {
            val recent=app.orubus.exwa.data.HistoryReader(ctx).page(chat.id)
            val item=recent.messages.lastOrNull{!it.fromMe && it.kind !in setOf("call","reaction","system")}
            if(item==null || item.deleted || item.viewOnce)problem="No recent message available to quote."
            else if(prefs.chatDraft(chat.id).first().isNotBlank())problem="This chat already has a draft. Open it to continue."
            else quote=item
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){problem="Couldn’t load the conversation. Try again from Chats."}
    }
    app.orubus.exwa.glass.LiquidAlertDialog(
        onDismissRequest=close,
        title={Text(chat?.name ?: if(action.reply)"Reply to a message" else "Open chat",maxLines=2)},
        text={
            Column(Modifier.fillMaxWidth().heightIn(max=380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(chat==null){
                    if(matches.isEmpty())Text("No visible chat matches “"+action.name.take(80)+"”. Try the saved name.")
                    if(matches.size>32)Text("Showing the first 32 matches. Use a longer name to narrow the list.")
                    matches.take(32).forEach { c ->
                        Row(Modifier.fillMaxWidth().clickable {
                            if(action.reply)selected=c.id else open(c.id,null)
                        }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                            app.orubus.exwa.ui.components.Avatar(c.name,40.dp,imageUrl=c.photoUri.orEmpty())
                            Column(Modifier.padding(start=12.dp)){
                                Text(c.name)
                                Text(if(c.isGroup)"Group" else c.phone?.takeIf{it.isNotBlank()} ?: "Direct chat",
                                    style=MaterialTheme.typography.bodySmall,color=LocalPal.current.textDim)
                            }
                        }
                    }
                }else if(!preview)Text("Message previews are private. Open this chat to reply.")
                else if(problem!=null)Text(problem.orEmpty())
                else if(quote==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                else quote?.let { item ->
                    Text(if(item.kind=="text")item.body.take(320) else item.kind.replaceFirstChar{it.uppercase()},
                        maxLines=4,color=LocalPal.current.textDim)
                    OutlinedTextField(text,{text=it.take(4000)},label={Text("Reply draft")},
                        minLines=2,maxLines=5,modifier=Modifier.fillMaxWidth())
                    if(text.isBlank())Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        suggestion(if(item.kind=="text")item.body else "").forEach { hint ->
                            SuggestionChip(onClick={text=hint},label={Text(hint)})
                        }
                    }
                    Text("Review your draft in the chat. Tap Send there to deliver it.",
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton={
            if(chat!=null)TextButton(onClick={
                val draft=quote?.takeIf{preview && problem==null}?.let{it.id to text.trim()}
                open(chat.id,draft)
            },enabled=!preview || problem!=null || (quote!=null && text.isNotBlank())){
                Text(if(quote==null || !preview)"Open chat" else "Review in chat")
            }
        },
        dismissButton={TextButton(onClick=close){Text("Cancel")}}
    )
}
