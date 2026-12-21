package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidModalBottomSheet as ModalBottomSheet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatusPrivacySheet(prefs:ExwaPrefs,friends:Boolean=false, close:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var directory by remember{mutableStateOf<StatusDirectory?>(null)}
    var choice by remember{mutableStateOf(StatusPrivacy())}
    var query by remember{mutableStateOf("")}
    var error by remember{mutableStateOf(false)}
    var saving by remember{mutableStateOf(false)}
    LaunchedEffect(prefs){
        try{
            val loaded=prefs.statusDirectory(context,friends)
            choice=loaded.privacy
            directory=loaded
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    val people=directory?.people.orEmpty()
    val count=remember(choice,people){choice.targets(people).size}
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal=16.dp).padding(bottom=20.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(if(friends)"Close friends" else "Status privacy",Modifier.weight(1f),fontSize=22.sp,fontWeight=FontWeight.Bold)
                TextButton(enabled=!saving && directory!=null && (count>0 || choice.mode=="contacts"),onClick={
                    saving=true
                    scope.launch{
                        try{prefs.saveOption(if(friends)"statusCloseFriends" else "statusAudience",choice.encode());close()}
                        catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(_:Exception){error=true;saving=false}
                    }
                }){Text("Done")}
            }
            Text(if(friends)"Only these people will see posts you share with Close friends." else "Who can see new updates from EXWA?",color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(error)Text("Couldn’t access status privacy. Try again.",color=MaterialTheme.colorScheme.error)
            if(directory==null && !error)LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f,fill=false)){
                if(!friends)items(listOf("contacts","except","only")){mode->
                    Row(Modifier.fillMaxWidth().clickable(enabled=!saving && directory!=null){
                        if(choice.mode!=mode)choice=if(directory?.privacy?.mode==mode)requireNotNull(directory).privacy else StatusPrivacy(mode)
                        query=""
                    }.heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(StatusPrivacy(mode).label,Modifier.weight(1f),fontSize=17.sp)
                        if(choice.mode==mode)Icon(Icons.Filled.Check,"Selected",tint=MaterialTheme.colorScheme.primary)
                    }
                }
                item{
                    HorizontalDivider()
                    Text("Recipients · "+count+"   ·   Applies to this account in EXWA only.",Modifier.padding(vertical=12.dp),
                        style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(choice.mode=="contacts")Text("Includes synced address book entries and matching phone contacts. Excludes private, locked and hidden chats.")
                    if(choice.mode=="except" || choice.mode=="only"){
                        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),singleLine=true,
                            placeholder={Text(if(choice.mode=="only")"Search people to include" else "Search contacts to exclude")})
                    }
                }
                if(choice.mode=="except" || choice.mode=="only"){
                    items(people.filter{(it.saved || choice.mode=="only") && (it.name.contains(query,true) || it.id.substringBefore('@').contains(query))},key={it.id}){entry->
                        val selected=entry.id in choice.ids
                        Row(Modifier.fillMaxWidth().clickable(enabled=!saving){
                            choice=choice.copy(ids=if(selected)choice.ids-entry.id else choice.ids+entry.id)
                        }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                            Checkbox(selected,null)
                            Column(Modifier.padding(start=12.dp)){
                                Text(entry.name)
                                Text("+"+entry.id.substringBefore('@'),style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
