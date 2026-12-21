package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.popupPanel
import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.launch

@Composable
internal fun ReceiptSettings(prefs:ExwaPrefs,chats:List<Chat>,close:()->Unit){
    val options by prefs.options.collectAsState(initial=null)
    val hidden by prefs.vaultChats.collectAsState(initial=null)
    val scope=rememberCoroutineScope()
    var query by remember{mutableStateOf("")}
    var error by remember{mutableStateOf(false)}
    var saving by remember{mutableStateOf(false)}
    fun write(key:String,value:String,id:String=""){
        if(saving)return
        saving=true
        scope.launch{
            try{prefs.saveOption(key,value,id); error=false}
            catch(e:java.io.IOException){error=true}
            finally{saving=false}
        }
    }
    val p=LocalPal.current
    Column(Modifier.fillMaxSize().background(p.bg).systemBarsPadding().imePadding()){
        app.orubus.exwa.ui.components.ExwaTopBar("Chat receipts",onBack=close)
        val o=options?:return@Column
        val vault=hidden?:return@Column
        val on=o.on("selective")
        val ghost=o.on("ghost")
        val rows=remember(o,vault,chats,query){chats.distinctBy{it.id}.filter{
            (it.id.endsWith("@lid") || it.id.endsWith("@s.whatsapp.net")) &&
                !vault.contains(it.id) && !o.concealed(it.id) && !o.on("private",it.id) &&
                (it.name.contains(query.trim(),true) || it.id.substringBefore('@').contains(query.trim()))
        }}
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=16.dp,vertical=12.dp)){
            item{
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.pill).padding(horizontal=16.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Custom receipts",Modifier.weight(1f),color=p.text,fontSize=17.sp,fontWeight=FontWeight.Medium)
                    Switch(on,{write("selective",it.toString())},enabled=!saving,
                        colors=SwitchDefaults.colors(uncheckedTrackColor=p.textDim.copy(alpha=.32f),uncheckedThumbColor=Color.White,
                            uncheckedBorderColor=Color.Transparent,checkedThumbColor=Color.White))
                }
                Text(if(!on)"Off. Your account’s delivery and read settings apply." else if(ghost)"Paused by Ghost mode. Your choices are saved." else
                    "Double ticks share delivery. Blue ticks also share reads. Single tick withholds both here. Other linked devices can still confirm delivery.",
                    Modifier.padding(horizontal=6.dp,vertical=10.dp),color=p.textDim,fontSize=14.sp,lineHeight=19.sp)
                if(error)Text("Couldn’t save. Try again.",color=MaterialTheme.colorScheme.error)
                if(on){
                    RuleMenu("Everyone",o.get("everyone").ifBlank{"inactive"},false,!saving){write("everyone",it)}
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth().popupPanel(p.pill,16.dp).padding(horizontal=10.dp).heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Default.Search,null,tint=p.textDim)
                        Box(Modifier.weight(1f).padding(6.dp)){
                            if(query.isEmpty())Text("Search chats",color=p.textDim)
                            BasicTextField(query,{query=it},singleLine=true,textStyle=LocalTextStyle.current.copy(color=p.text),cursorBrush=SolidColor(p.text),modifier=Modifier.fillMaxWidth())
                        }
                        if(query.isNotEmpty())IconButton(onClick={query=""}){Icon(Icons.Default.Cancel,"Clear search")}
                    }
                    Text("Direct chats",Modifier.padding(vertical=12.dp),color=p.textDim,fontSize=14.sp)
                    if(rows.isEmpty())Text("No matching chats",color=p.textDim)
                }
            }
            if(on) items(rows,key={it.id}){chat->
                val mode=o.get("receipt",chat.id)
                Row(Modifier.fillMaxWidth().heightIn(min=64.dp),verticalAlignment=Alignment.CenterVertically){
                    app.orubus.exwa.ui.components.ChatAvatar(chat,40.dp)
                    Box(Modifier.weight(1f).padding(start=10.dp)){
                        RuleMenu(chat.name,mode,true,!saving,o.receiptMode(chat.id)){write("receipt",it,chat.id)}
                    }
                }
                HorizontalDivider(Modifier.padding(start=50.dp),thickness=Dp.Hairline,color=p.textDim.copy(alpha=.23f))
            }
            item{Text("This does not change your online status. WhatsApp and other linked devices can still show two ticks. Private and locked chats stay excluded.",
                Modifier.padding(8.dp,18.dp),fontSize=13.sp,lineHeight=18.sp,color=p.textDim)}
        }
    }
}

@Composable
private fun RuleMenu(title:String,mode:String,inherit:Boolean,enabled:Boolean,effective:String=mode,save:(String)->Unit){
    val p=LocalPal.current
    var expanded by remember{mutableStateOf(false)}
    val options=linkedMapOf("" to "Use Everyone setting","quiet" to "Single tick","delivery" to "Double ticks","read" to "Blue ticks","inactive" to "Inactive delivery")
    val blue=if(p.dark)Color(0xFF5EC6FF) else Color(0xFF0063B5)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if(inherit)Color.Transparent else p.pill)
        .clickable(enabled=enabled){expanded=true}.padding(horizontal=if(inherit)0.dp else 14.dp,vertical=9.dp),
        verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Text(title,fontSize=16.sp,fontWeight=FontWeight.Medium,color=p.text,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text((if(inherit && mode.isBlank())"Default · " else "")+options[effective].orEmpty(),
                color=if(effective=="read")blue else p.textDim,fontSize=13.sp,lineHeight=18.sp)
        }
        Box{
            Icon(when(effective){"quiet"->Icons.Default.Check;"inactive"->Icons.Default.Schedule;else->Icons.Default.DoneAll},null,
                tint=if(effective=="read")blue else p.textDim)
            DropdownMenu(expanded,{expanded=false}){
                options.forEach{(id,name)->
                    if(id.isNotBlank() || inherit)DropdownMenuItem(text={Text(name)},leadingIcon={
                        if(id==mode)Icon(Icons.Default.Check,"Selected",tint=MaterialTheme.colorScheme.primary)
                    },onClick={expanded=false;save(id)})
                }
            }
        }
        Icon(Icons.Default.ExpandMore,"Change",tint=p.textDim)
    }
}
