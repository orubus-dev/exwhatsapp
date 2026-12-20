package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.theme.LocalPal
import app.orubus.exwa.ui.components.*
import org.json.JSONObject
import kotlinx.coroutines.*

private suspend fun blockRequest(id:String,desired:Boolean?=null):JSONObject{
    val parameters=JSONObject().put("chatId",id)
    if(desired!=null)parameters.put("blocked",desired)
    val response=CoreBus.request(if(desired==null)"blocklist.get" else "blocklist.change",parameters)
    check(response.optBoolean("ok")){response.optString("error")}
    return response.getJSONObject("result").also{if(desired!=null)check(it.getBoolean("blocked")==desired)}
}

@Composable
internal fun BlockControl(id:String,title:String,known:Boolean?=null,updated:()->Unit={}){
    if(!app.orubus.exwa.call.CallWire.direct(id))return
    val pal=LocalPal.current
    var blocked by remember(id){mutableStateOf(known)}
    var confirm by remember(id){mutableStateOf(false)}
    var busy by remember(id){mutableStateOf(false)}
    var error by remember(id){mutableStateOf("")}
    var retry by remember(id){mutableIntStateOf(0)}
    var self by remember(id){mutableStateOf(false)}
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    LaunchedEffect(id,retry){
        if(known!=null && retry==0)return@LaunchedEffect
        error=""
        try{blocked=blockRequest(id).getBoolean("blocked")}
        catch(e:CancellationException){throw e}
        catch(e:Exception){if(e.message=="Your account")self=true else error="Check block status again"}
    }
    if(self)return
    val verb=if(blocked==true)"Unblock" else "Block"
    val color=if(blocked==false)MaterialTheme.colorScheme.error else pal.text
    Row(Modifier.fillMaxWidth().clickable(enabled=!busy && (blocked!=null || error.isNotEmpty())){
        if(error.isNotBlank())retry++ else confirm=true
    }.padding(horizontal=16.dp,vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Filled.Block,null,tint=color,modifier=Modifier.size(21.dp))
        Text(when{error.isNotEmpty()->error;blocked==null->"Checking block status…";else->verb+" "+title},
            Modifier.weight(1f).padding(start=12.dp),color=color,maxLines=2,overflow=TextOverflow.Ellipsis)
        if(busy)CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text(verb+" "+title+"?")},
        text={Text(if(blocked==true)"This contact can message and call you again." else
            "This changes your linked account’s block list. Your existing chat stays here.")},
        confirmButton={TextButton(onClick={
            val desired=blocked!=true
            confirm=false;busy=true
            scope.launch{
                try{
                    blockRequest(id,desired)
                    blocked=desired
                    ctx.notice(if(desired)"Contact blocked" else "Contact unblocked")
                    updated()
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    error="Refresh block status"
                    ctx.notice(if(e.message=="Contact number unavailable")"No verified number for this contact." else "Change unconfirmed. Check your connection and refresh.")
                }finally{busy=false}
            }
        }){Text(verb,color=color)}},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
}

@Composable
internal fun BlockedContacts(prefs:ExwaPrefs,chats:List<Chat>,close:()->Unit){
    val pal=LocalPal.current
    val context=LocalContext.current
    var rows by remember{mutableStateOf<Map<String,String>?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var failed by remember{mutableStateOf(false)}
    val contacts=remember(chats){chats.associateBy{it.id}}
    LaunchedEffect(refresh){
        failed=false
        try{
            val entries=blockRequest("").getJSONArray("entries")
            val keys=(0 until entries.length()).map{entries.getString(it)}.toSet()
            val names=HistoryReader(context).people(keys,prefs)
            rows=keys.associateWith{names[it]?:contacts[it]?.name?:HistoryReader.title(it,"")}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
    }
    Column(Modifier.fillMaxSize().systemBarsPadding()){
        ExwaTopBar("Blocked contacts",onBack=close)
        if(failed)TextButton(onClick={refresh++}){Text("Couldn’t load your block list. Retry")}
        else if(rows==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        else if(rows?.isEmpty()==true)Text("No blocked contacts",Modifier.padding(20.dp),color=pal.textDim)
        LazyColumn{items(rows.orEmpty().toList(),key={it.first}){(id,name)->
            BlockControl(id,name,true){refresh++}
            HorizontalDivider(color=pal.text.copy(.10f))
        }}
    }
}
