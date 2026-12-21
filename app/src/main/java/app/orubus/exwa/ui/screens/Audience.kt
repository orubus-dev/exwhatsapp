package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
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
    val group get() = id.endsWith("@g.us")
    val key get() = if(group)id else phone?.filter(Char::isDigit)?.takeIf{it.isNotEmpty()} ?: id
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
        row.key !in blocked && row.id!=own && row.key!=HistoryReader.number(own)?.filter(Char::isDigit) &&
            (row.id.endsWith("@s.whatsapp.net") || row.id.endsWith("@lid") || row.id.endsWith("@g.us"))
    }.distinctBy { it.id }.distinctBy { it.key }.sortedBy { it.name.lowercase() }
}

internal fun filterForwardTargets(rows:List<ForwardTarget>,term:String,filter:String,recent:List<String>):List<ForwardTarget>{
    val matches=rows.filter{it.matches(term)}
    return when(filter){
        "Recent"->matches.filter{it.id in recent}.sortedBy{recent.indexOf(it.id)}
        "Groups"->matches.filter{it.group}
        "Contacts"->matches.filterNot{it.group}
        else->matches
    }
}

@Composable
internal fun Audience(close:()->Unit,preview:String="",messages:List<Message> = emptyList(),toStatus:(()->Unit)?=null,submit:(List<String>)->Unit){
    val ctx=LocalContext.current
    var confirm by remember{mutableStateOf(false)}
    var filter by remember{mutableStateOf("All")}
    var recent by remember{mutableStateOf(emptyList<String>())}
    var selected by remember{mutableStateOf(setOf<String>())}
    var term by remember{mutableStateOf("")}
    var failed by remember { mutableStateOf(false) }
    var attempt by remember{mutableIntStateOf(0)}
    val rows by produceState<List<ForwardTarget>?>(null,attempt){
        failed=false
        value=null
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
            val contacts=try{history.contacts().map { ForwardTarget(it.jid, labels[it.jid] ?: it.name,it.number) }}
                catch(_:SecurityException){emptyList()}
            val eligible=forwardTargets(historyRows + contacts,own) { it in hidden || options.concealed(it) }
            val available=eligible.mapTo(hashSetOf()){it.id}
            recent=historyRows.map{it.id}.filter{it in available}.take(24)
            eligible
        }.onFailure { if(it is kotlinx.coroutines.CancellationException) throw it else failed=true }
            .getOrDefault(emptyList())
    }
    val visible=remember(rows,term,filter,recent) {
        filterForwardTargets(rows.orEmpty(),term,filter,recent)
    }
    val list=rememberLazyListState()
    LaunchedEffect(term,filter){ list.scrollToItem(0) }
    Dialog(onDismissRequest=close, properties=DialogProperties(
        usePlatformDefaultWidth=false, decorFitsSystemWindows=false
    )) {
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Forward to "+selected.size+"?")},
            text={LazyColumn(Modifier.heightIn(max=340.dp)){
                items(rows.orEmpty().filter{it.id in selected}){Text(it.name,maxLines=1,overflow=TextOverflow.Ellipsis)}
                if(messages.isNotEmpty())item{HorizontalDivider(Modifier.padding(vertical=8.dp))}
                if(preview.isNotBlank())item{Text(preview,maxLines=3,overflow=TextOverflow.Ellipsis)}
                items(messages){ForwardPreview(it)}
            }},confirmButton={TextButton({confirm=false;submit(selected.toList())}){Text("Forward")}},
            dismissButton={TextButton({confirm=false}){Text("Cancel")}})
        val keyboard=LocalSoftwareKeyboardController.current
        val view=androidx.compose.ui.platform.LocalView.current
        DisposableEffect(view) {
            val window=(view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            onDispose {}
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().imePadding()
        ){
            val compact=compactForwardSearch(maxHeight.value,LocalDensity.current.fontScale)
            val message=when {
                failed -> "Couldn’t load contacts."
                rows?.isEmpty()==true -> "No eligible contacts synced yet."
                rows!=null && visible.isEmpty() -> "No matching contacts"
                else -> null
            }
            Surface(shape=RoundedCornerShape(if(compact)18.dp else 26.dp),
                color=MaterialTheme.colorScheme.surface,tonalElevation=3.dp) {
                Column(Modifier.fillMaxSize().padding(if(compact)4.dp else 12.dp)){
                    if(!compact) Text("Forward to…", Modifier.padding(horizontal=10.dp,vertical=8.dp),
                        style=MaterialTheme.typography.titleLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick=close){Icon(Icons.Filled.Close,"Cancel forwarding")}
                        OutlinedTextField(term,{term=it},Modifier.weight(1f),
                            placeholder={Text(if(compact)"Search" else "Search contacts",maxLines=1,overflow=TextOverflow.Ellipsis)},
                            singleLine=true,shape=RoundedCornerShape(20.dp),
                            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                            keyboardActions=KeyboardActions(onSearch={keyboard?.hide()}))
                        FilledIconButton(enabled=selected.isNotEmpty(),onClick={keyboard?.hide();confirm=true}) {
                            Icon(Icons.AutoMirrored.Filled.Send,
                                if(selected.isEmpty())"Forward" else "Forward to "+selected.size+" selected")
                        }
                    }
                    if(!compact){
                        if(preview.isNotBlank())Text(preview,Modifier.padding(8.dp),maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(messages.size==1)ForwardPreview(messages.first())
                        if(messages.size>1)Text("${messages.size} messages",Modifier.padding(8.dp),style=MaterialTheme.typography.bodyMedium)
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            for(label in listOf("All","Recent","Groups","Contacts"))FilterChip(filter==label,{filter=label},{Text(label)})
                        }
                    }
                    if(rows==null)LoadingRows("Recipients",3)
                    LazyColumn(Modifier.weight(1f,fill=false).fillMaxWidth(),state=list){
                        if(toStatus!=null && term.isBlank() && selected.isEmpty())item("send-to-status"){
                            Row(Modifier.fillMaxWidth().clickable{keyboard?.hide();toStatus()}
                                .padding(horizontal=8.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                                LineSymbol("Updates",MaterialTheme.colorScheme.primary,"My status",modifier=Modifier.size(34.dp))
                                Spacer(Modifier.width(12.dp))
                                Column{
                                    Text("My status",style=MaterialTheme.typography.titleMedium)
                                    Text("Review audience and edit",style=MaterialTheme.typography.bodySmall)
                                }
                            }
                            HorizontalDivider()
                        }
                        if (message!=null) item {
                            Text(message,Modifier.padding(10.dp),style=MaterialTheme.typography.bodySmall)
                            if(failed)TextButton(onClick={attempt++}){Text("Retry")}
                        }
                        else if(selected.isNotEmpty()) item {
                            Text(selected.size.toString()+" selected",Modifier.padding(horizontal=10.dp,vertical=4.dp),
                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                        }
                        items(visible,key={it.id}) { target ->
                            val id=target.id
                            val checked=id in selected
                            val enabled=true
                            Row(Modifier.fillMaxWidth().toggleable(value=checked,enabled=enabled,role=Role.Checkbox){
                                keyboard?.hide()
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
            }
        }
    }
}

// Reserve a row for a result when the keyboard takes most of the viewport.
internal fun compactForwardSearch(heightDp:Float, fontScale:Float) =
    heightDp < 250f * fontScale.coerceIn(1f, 1.6f)
