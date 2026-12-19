package app.orubus.exwa.ui.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import app.orubus.exwa.ui.components.Avatar
import androidx.compose.foundation.selection.toggleable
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

internal data class ForwardTarget(val id:String, val name:String, val phone:String?=HistoryReader.number(id), val photo:String?=null) {
    val key get() = phone ?: id
    fun matches(query:String):Boolean {
        val term=query.trim()
        val digits=term.filter(Char::isDigit)
        return term.isBlank() || name.contains(term,true) ||
            (digits.isNotEmpty() && term.none(Char::isLetter) && phone?.contains(digits)==true)
    }
}

internal fun forwardTargets(all:List<ForwardTarget>, own:String, excluded:(String)->Boolean):List<ForwardTarget> {
    // A linked identity and a contact can refer to the same person. If either
    // is hidden, omit both. Keep the real chat id for any forwarding action.
    val blocked = all.filter { excluded(it.id) }.mapTo(mutableSetOf()) { it.key }
    return all.filter { row ->
        row.key !in blocked && row.id!=own && row.phone?.let { it==HistoryReader.number(own) } != true &&
            (row.id.endsWith("@s.whatsapp.net") || row.id.endsWith("@lid") || row.id.endsWith("@g.us"))
    }.distinctBy { it.key }.sortedBy { it.name.lowercase() }
}

@Composable
internal fun Audience(close:()->Unit,submit:(List<String>)->Unit){
    val ctx=LocalContext.current
    var selected by remember{mutableStateOf(setOf<String>())}
    var term by remember{mutableStateOf("")}
    var failed by remember { mutableStateOf(false) }
    val rows by produceState<List<ForwardTarget>?>(null){
        value=runCatching{
            val history=HistoryReader(ctx)
            val prefs=ExwaPrefs(ctx)
            val hidden=prefs.vaultChats.first()
            val options=prefs.options.first()
            val own=prefs.phone.first().filter{it.isDigit()}+"@s.whatsapp.net"
            val labels=prefs.labels.first()
            val historyRows=history.chats(prefs.phoneAliases.first(),prefs.localMatches.first()).map {
                ForwardTarget(it.id, labels[it.id] ?: it.name, it.phone, it.photoUri)
            }
            val contacts=history.contacts().map { ForwardTarget(it.jid, labels[it.jid] ?: it.name,it.number) }
            forwardTargets(historyRows + contacts,own) { it in hidden || options.concealed(it) }
        }.onFailure { if(it is kotlinx.coroutines.CancellationException) throw it else failed=true }
            .getOrDefault(emptyList())
    }
    val visible=remember(rows,term) { rows.orEmpty().filter { it.matches(term) } }
    AlertDialog(onDismissRequest=close, title={Text("Forward to…")},text={
        Column {
            OutlinedTextField(term,{term=it},Modifier.fillMaxWidth(),
                label={Text("Search contacts")},singleLine=true,shape=androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
            Spacer(Modifier.height(10.dp))
            when {
                rows==null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed -> Text("Couldn’t load contacts. Reopen Forward to try again.")
                rows.isNullOrEmpty() -> Text("No eligible contacts synced yet.")
                visible.isEmpty() -> Text("No matching contacts")
                selected.size==5 -> Text("5 selected · Deselect a chat to add another",style=MaterialTheme.typography.bodySmall)
            }
            LazyColumn(Modifier.heightIn(max=360.dp)){
                items(visible,key={it.id}) { target ->
                    val id=target.id
                    val checked=id in selected
                    val enabled=checked || selected.size<5
                    Row(Modifier.fillMaxWidth().toggleable(value=checked,enabled=enabled,role=Role.Checkbox){
                        selected=if(checked)selected-id else selected+id
                    }.heightIn(min=56.dp).padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                        Avatar(target.name,36.dp,target.id.hashCode(),target.photo)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(target.name,maxLines=2,overflow=TextOverflow.Ellipsis)
                            val number=target.phone
                            if(number!=null && target.name.filter(Char::isDigit)!=number.drop(1))
                                Text(HistoryReader.formatted(number),style=MaterialTheme.typography.bodySmall,
                                    maxLines=1,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Checkbox(checked,null,enabled=enabled)
                    }
                }
            }
        }
    },confirmButton={TextButton(enabled=selected.isNotEmpty(),onClick={submit(selected.toList())}){
        Text(if(selected.isEmpty()) "Forward" else "Forward ("+selected.size+")")
    }},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}
