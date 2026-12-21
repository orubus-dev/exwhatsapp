package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.Chat
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.ui.components.ChatAvatar
import app.orubus.exwa.ui.components.ExwaTopBar
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class PersonalList(val id:String,val name:String,val members:Set<String>)

internal fun decodeLists(raw:String):List<PersonalList> {
    if(raw.isBlank())return emptyList()
    val data=JSONArray(raw)
    return List(data.length()){ i->
        val row=data.getJSONObject(i)
        val ids=row.getJSONArray("members")
        PersonalList(row.getString("id"),row.getString("name"),
            (0 until ids.length()).mapTo(linkedSetOf()){ids.getString(it)})
    }.distinctBy{it.id}
}

internal fun encodeLists(lists:List<PersonalList>)=JSONArray(lists.map{
    JSONObject().put("id",it.id).put("name",it.name).put("members",JSONArray(it.members.toList()))
}).toString()

internal fun availableName(name:String,id:String,lists:List<PersonalList>):Boolean =
    name.trim().length in 1..36 && lists.none {it.id!=id && it.name.equals(name.trim(),true)} &&
    listOf("All","Unread","Favorites","Groups","Questions","Archived","No history").none{it.equals(name.trim(),true)}

@Composable
internal fun ListManager(initial:List<PersonalList>,contacts:List<Chat>,prefs:ExwaPrefs,
                         close:()->Unit,apply:(String)->Unit) {
    val scope=rememberCoroutineScope()
    var lists by remember {mutableStateOf(initial)}
    var editing by remember {mutableStateOf<PersonalList?>(null)}
    var removed by remember {mutableStateOf<Pair<Int,PersonalList>?>(null)}
    var saving by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf(false)}
    var name by remember {mutableStateOf("")}
    var picks by remember {mutableStateOf(setOf<String>())}
    var query by remember {mutableStateOf("")}
    fun edit(list:PersonalList) {
        name=list.name
        picks=list.members
        query=""
        editing=list
    }
    fun back(){if(!saving){if(editing!=null)editing=null else close()}}
    fun save(updated:List<PersonalList>,done:()->Unit) {
        if(saving)return
        saving=true
        error=false
        scope.launch {
            try {
                prefs.saveOption("personalLists",encodeLists(updated))
                lists=updated
                done()
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){error=true}
            finally{saving=false}
        }
    }
    FullPage(::back){
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal=12.dp)){
            val item=editing
            ExwaTopBar(if(item==null)"Chat lists" else if(item.name.isBlank())"New list" else "Edit list",onBack=::back)
            if(error)Text("Couldn’t save changes. Try again.",color=MaterialTheme.colorScheme.error)
            if(item==null){
                TextButton(onClick={edit(PersonalList(java.util.UUID.randomUUID().toString(),"",emptySet()))},enabled=!saving){
                    Icon(Icons.Filled.Add,null)
                    Text("New list")
                }
                Text("Lists are private to this account on this device. Removing a list keeps every chat.",
                    Modifier.padding(10.dp),fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                removed?.let { (index,list)->
                    TextButton(enabled=!saving,onClick={
                        save(lists.toMutableList().apply{add(index.coerceAtMost(size),list)}){removed=null}
                    }) {Text("Undo removal of "+list.name)}
                }
                val visible=contacts.mapTo(hashSetOf()){it.id}
                LazyColumn {
                    items(lists,key={it.id}){list->
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable(enabled=!saving){apply(list.id)}.padding(12.dp)){
                                Text(list.name,fontWeight=FontWeight.SemiBold)
                                Text("Chats · "+list.members.count{it in visible},fontSize=14.sp)
                            }
                            IconButton(enabled=!saving,onClick={edit(list)}){Icon(Icons.Filled.Edit,"Edit "+list.name)}
                            IconButton(enabled=!saving,onClick={
                                val index=lists.indexOf(list)
                                save(lists-list){removed=index to list}
                            }){Icon(Icons.Filled.DeleteOutline,"Remove "+list.name)}
                        }
                    }
                }
            }else{
                val valid=availableName(name,item.id,lists)
                OutlinedTextField(name,{name=it.take(36)},Modifier.fillMaxWidth(),singleLine=true,
                    enabled=!saving,label={Text("List name")},isError=name.isNotBlank()&&!valid)
                if(!valid && name.isNotBlank())Text("Choose a different list name.",color=MaterialTheme.colorScheme.error)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(query,{query=it},Modifier.weight(1f),singleLine=true,label={Text("Find chats")})
                    TextButton(enabled=valid&&!saving,onClick={
                        val result=item.copy(name=name.trim(),members=picks)
                        val updated=if(item in lists)lists.map{if(it.id==item.id)result else it} else lists+result
                        save(updated){removed=null;editing=null}
                    }){Text("Save")}
                }
                LazyColumn {
                    items(contacts.filter{it.name.contains(query.trim(),true)},key={it.id}){chat->
                        val checked=chat.id in picks
                        Row(Modifier.fillMaxWidth().clickable(enabled=!saving){
                            picks=if(checked)picks-chat.id else picks+chat.id
                        }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                            ChatAvatar(chat,40.dp)
                            Text(chat.name,Modifier.weight(1f).padding(horizontal=10.dp),maxLines=1,overflow=TextOverflow.Ellipsis)
                            Checkbox(checked,null)
                        }
                    }
                }
            }
        }
    }
}
