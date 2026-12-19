package app.orubus.exwa.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.*
import kotlinx.coroutines.flow.first

@Composable
internal fun Audience(close:()->Unit,submit:(List<String>)->Unit){
    val ctx=LocalContext.current
    var selected by remember{mutableStateOf(setOf<String>())}
    var term by remember{mutableStateOf("")}
    val rows by produceState<List<Pair<String,String>>?>(null){
        value=runCatching{
            val history=HistoryReader(ctx)
            val prefs=ExwaPrefs(ctx)
            val hidden=prefs.vaultChats.first()
            val options=prefs.options.first()
            val own=prefs.phone.first().filter{it.isDigit()}+"@s.whatsapp.net"
            (history.chats().map{it.id to it.name}+history.contacts().map{it.jid to it.name})
                .distinctBy{it.first}.filter{(id,_)->
                    id!=own && !hidden.contains(id) && !options.concealed(id) &&
                    (id.endsWith("@s.whatsapp.net") || id.endsWith("@lid") || id.endsWith("@g.us"))
                }.sortedBy{it.second.lowercase()}
        }.getOrDefault(emptyList())
    }
    AlertDialog(onDismissRequest=close,title={Text("Forward to…")},text={
        Column {
            OutlinedTextField(term,{term=it},label={Text("Search contacts")},singleLine=true)
            if(rows==null)LinearProgressIndicator() else if(rows.isNullOrEmpty())Text("No eligible contacts synced yet.")
            LazyColumn(Modifier.heightIn(max=360.dp)){
                items(rows.orEmpty().filter{it.second.contains(term,true)||it.first.contains(term)},key={it.first}){(id,name)->
                    Row(Modifier.fillMaxWidth().clickable{
                        selected=if(id in selected)selected-id else if(selected.size<5)selected+id else selected
                    }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                        Checkbox(id in selected,null)
                        Spacer(Modifier.width(10.dp))
                        Column {Text(name);if(id.endsWith("@s.whatsapp.net"))Text("+"+id.substringBefore('@'),style=MaterialTheme.typography.bodySmall)}
                    }
                }
            }
        }
    },confirmButton={TextButton(enabled=selected.isNotEmpty(),onClick={submit(selected.toList())}){
        Text("Forward to "+selected.size)
    }},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}
