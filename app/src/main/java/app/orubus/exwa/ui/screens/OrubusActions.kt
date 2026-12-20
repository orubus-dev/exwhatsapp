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

internal val orubusPink=Color(0xffff4fac)
@Composable internal fun orubusSurface()=if(LocalPal.current.dark)Color(0xff2e2e2e) else Color(0xffededf0)
@Composable internal fun orubusCanvas()=when {
    LocalLiquidMode.current -> if(LocalPal.current.dark)Color(0xff101216) else Color(0xfff9fafc)
    LocalPal.current.dark -> Color(0xff101216)
    else -> Color.White
}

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
            listOf(orubusPink.copy(if(dark).10f else .07f),Color.Transparent),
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
            Column(Modifier.orubusPanel(RoundedCornerShape(22.dp)).padding(18.dp)){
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
            .background(if(selected)orubusPink.copy(.13f) else Color.Transparent)
            .clickable(onClickLabel=label,onClick=run),
            contentAlignment=Alignment.Center){
            Icon(icon,label,Modifier.size(19.dp),tint=if(selected){if(pal.dark)orubusPink else Color(0xffad1666)} else pal.textDim)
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
