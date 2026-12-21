package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.glass.LiquidAlertDialog
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.components.ExwaTopBar
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal enum class Space(val label:String) {
    GROUP("group"), COMMUNITY("community"), CHANNEL("channel")
}

@Composable
internal fun SpaceActions(start:(Space)->Unit) {
    Space.values().forEach { type ->
        TextButton(onClick={start(type)}) {
            Icon(when(type) {
                Space.GROUP->Icons.Default.GroupAdd
                Space.COMMUNITY->Icons.Default.Groups
                Space.CHANNEL->Icons.Default.Campaign
            },null)
            Spacer(Modifier.width(12.dp))
            Text("New "+type.label)
        }
    }
}

internal fun spaceParticipant(id:String,phone:String,owner:String):Boolean {
    val user=id.substringBefore('@')
    if(user.isEmpty() || user.any{it !in '0'..'9'} || owner.isEmpty() ||
        phone.filter(Char::isDigit)==owner)return false
    return when(id.substringAfter('@',"")){
        "lid"->user.length<=20
        "s.whatsapp.net"->user.length in 7..15 && user.first()!='0' && user!=owner
        else->false
    }
}

internal fun createdSpaceId(type:Space,response:JSONObject):String? {
    if(!response.optBoolean("ok"))return null
    val result=response.optJSONObject("result")?:return null
    if(result.optString("kind")!=type.label)return null
    val jid=result.optString("jid")
    val domain=if(type==Space.CHANNEL)"@newsletter" else "@g.us"
    val number=jid.removeSuffix(domain)
    return jid.takeIf{jid.endsWith(domain) && number.length in 1..20 && number.all{it in '0'..'9'}}
}

private fun accountDigits(value:String)=value.substringBefore('@').substringBefore(':').substringBefore('.').filter(Char::isDigit)

// Check current privacy settings and ownership again after the review screen.
// No automatic retry, outbox job, invite fallback or synthetic local chat.
private suspend fun createSpace(prefs:ExwaPrefs,owner:String,type:Space,title:String,
                                details:String,participants:List<String>):JSONObject {
    fun reject(reason:String)=JSONObject().put("ok",false).put("error",reason)
    if(!prefs.linked.first() || accountDigits(prefs.phone.first())!=owner)return reject("Account changed")
    if(participants.isNotEmpty()){
        val options=prefs.options.first()
        val privateIds=options.privateAuthors(prefs.vaultChats.first(),prefs.localMatches.first()+prefs.phoneAliases.first())
        if(privateIds==null || participants.any{it in privateIds || options.concealed(it)})return reject("Check creation details")
    }
    return CoreBus.request("spaces.create",JSONObject()
        .put("confirmed",true).put("kind",type.label).put("name",title.trim())
        .put("description",details.trim()).put("owner",owner).put("members",JSONArray(participants)))
}

@Composable
internal fun CreateSpace(type:Space,entries:List<Triple<String,String,String>>,ready:Boolean,
                         close:()->Unit,open:(String)->Unit) {
    val context=LocalContext.current.applicationContext
    val prefs=remember(context){ExwaPrefs(context)}
    val phone by prefs.phone.collectAsStateWithLifecycle(initialValue="")
    val owner=accountDigits(phone)
    val people=remember(entries,owner){
        entries.mapNotNull{(id,label,phoneNumber)->
            val jid=HistoryReader.base(id)
            if(spaceParticipant(jid,phoneNumber,owner))Triple(jid,label,phoneNumber) else null
        }.distinctBy{it.first}.distinctBy{it.third.filter(Char::isDigit).ifEmpty{it.first}}
    }
    val scope=rememberCoroutineScope()
    val group=type==Space.GROUP
    var title by rememberSaveable{mutableStateOf("")}
    var details by rememberSaveable{mutableStateOf("")}
    var query by rememberSaveable{mutableStateOf("")}
    var selected by rememberSaveable{mutableStateOf<List<String>>(emptyList())}
    val selectedIds=remember(selected){selected.toSet()}
    val chosen=remember(people,selectedIds){people.filter{it.first in selectedIds}}
    val matching=remember(people,query){
        val digits=query.filter(Char::isDigit)
        people.filter{it.second.contains(query.trim(),true) ||
            (digits.isNotEmpty() && it.third.filter(Char::isDigit).contains(digits))}
    }
    var reviewFor by remember{mutableStateOf<String?>(null)}
    var waiting by remember{mutableStateOf(false)}
    // After activity recreation an outstanding mutation is uncertain. Never
    // retry it from saved state or let the user tap through a duplicate.
    var dispatched by rememberSaveable{mutableStateOf(false)}
    var created by rememberSaveable{mutableStateOf<String?>(null)}
    var stored by rememberSaveable{mutableStateOf(false)}
    var failures by rememberSaveable{mutableIntStateOf(0)}
    var problem by remember{mutableStateOf<String?>(null)}
    val canReview=title.isNotBlank() && owner.length in 7..15 && !dispatched &&
        (!group || (ready && chosen.isNotEmpty() && chosen.size==selected.size))
    val back:()->Unit={if(!waiting)close()}
    FullPage(back){
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal=16.dp)){
            ExwaTopBar("New "+type.label,onBack=back)
            if(dispatched){
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical=24.dp),
                    verticalArrangement=Arrangement.spacedBy(14.dp)){
                    if(waiting){
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Creating "+type.label+"…")
                    }else{
                        val id=created
                        if(id==null)Text("Creation couldn’t be confirmed. Check your synced "+type.label+" list before trying again.")
                        else{
                            Text(title.trim(),style=MaterialTheme.typography.headlineSmall)
                            Text(when {
                                !stored->"Created. Waiting for the local list to sync."
                                type==Space.CHANNEL->"Channel created. Find it in Updates under Channels."
                                type==Space.COMMUNITY->"Community created. Find it in Groups."
                                else->"Group created."
                            })
                            if(failures>0)Text("People who couldn’t be added • "+failures)
                            if(group && stored)Button({open(id)}){Text("Open group")}
                        }
                        OutlinedButton(close){Text("Done")}
                    }
                }
            }else{
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    item{
                        OutlinedTextField(title,{title=it.filterNot(Char::isISOControl).take(100)},Modifier.fillMaxWidth(),
                            label={Text("Name")},singleLine=true,shape=RoundedCornerShape(16.dp))
                    }
                    if(!group)item{
                        OutlinedTextField(details,{details=it.filter{c->c=='\n'||!c.isISOControl()}.take(512)},
                            Modifier.fillMaxWidth(),label={Text("Description (optional)")},minLines=3,maxLines=5,
                            shape=RoundedCornerShape(16.dp))
                    }
                    if(group){
                        item{
                            OutlinedTextField(query,{query=it.take(120)},Modifier.fillMaxWidth(),
                                label={Text("Find people")},singleLine=true,shape=RoundedCornerShape(16.dp))
                            Text("Selected • "+selected.size+" / 256",Modifier.padding(vertical=8.dp),color=LocalPal.current.textDim)
                            if(ready && selected.size!=chosen.size)TextButton({selected=chosen.map{it.first}}){
                                Text("Remove unavailable selections")
                            }
                        }
                        if(!ready)item{LoadingRows("Contacts",4)}
                        else if(matching.isEmpty())item{Text("No matching contacts",Modifier.padding(vertical=12.dp))}
                        else items(matching,key={it.first}){(id,label,number)->
                            val active=id in selectedIds
                            val enabled=active || selected.size<256
                            Row(Modifier.fillMaxWidth().clickable(enabled=enabled,role=Role.Checkbox){
                                selected=if(active)selected-id else selected+id
                            }.padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                                Avatar(label,42.dp,id.hashCode())
                                Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                                    Text(label,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    if(number.isNotBlank() && label!=number)
                                        Text(number,color=LocalPal.current.textDim,style=MaterialTheme.typography.bodySmall)
                                }
                                Checkbox(active,null,enabled=enabled)
                            }
                        }
                    }
                }
                problem?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                Button({reviewFor=owner;problem=null},Modifier.fillMaxWidth().padding(vertical=10.dp),enabled=canReview){
                    Text("Review "+type.label)
                }
            }
        }
    }
    val account=reviewFor
    if(account!=null && !dispatched){
        LiquidAlertDialog(onDismissRequest={reviewFor=null},title={Text("Create "+type.label+"?")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(title.trim(),style=MaterialTheme.typography.titleMedium)
                Text("From account ending in "+account.takeLast(4))
                when(type){
                    Space.GROUP->{
                        Text("These people may be added and notified.")
                        chosen.forEach{(_,name,number)->Text(if(number.isBlank() || number==name)name else "$name · $number")}
                    }
                    Space.COMMUNITY->Text("This creates a general chat. Joining requires approval and members can create groups.")
                    Space.CHANNEL->Text("Your channel name and description may be visible publicly.")
                }
                if(details.isNotBlank())Text(details.trim())
            }
        },dismissButton={TextButton({reviewFor=null}){Text("Cancel")}},confirmButton={
            TextButton(enabled=canReview && owner==account,onClick={
                if(!dispatched && reviewFor==owner){
                    reviewFor=null
                    waiting=true
                    dispatched=true
                    val participants=selected.toList()
                    scope.launch{
                        try{
                            val response=createSpace(prefs,account,type,title,details,participants)
                            val id=createdSpaceId(type,response)
                            if(id!=null){
                                stored=response.getJSONObject("result").optBoolean("stored")
                                failures=response.getJSONObject("result").optInt("failedMembers").coerceAtLeast(0)
                                created=id
                            }else{
                                problem=when(response.optString("error")){
                                    "Offline"->"You’re offline. Reconnect and try again."
                                    "Account changed"->"The linked account changed. Reopen this page."
                                    "Check creation details"->"Check the name and selected people, then try again."
                                    "Creation declined"->"WhatsApp declined this request. Creation may be unavailable for this account."
                                    else->null
                                }
                                if(problem!=null)dispatched=false
                            }
                        }catch(e:CancellationException){
                            currentCoroutineContext().ensureActive()
                        }catch(_:Exception){
                            // Delivery is uncertain. Keep the draft non-submittable.
                        }finally{waiting=false}
                    }
                }
            }){Text("Create "+type.label)}
        })
    }
}
