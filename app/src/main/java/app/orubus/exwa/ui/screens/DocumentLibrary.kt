package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.TimeFmt
import app.orubus.exwa.ui.components.ExwaTopBar
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun DocumentLibrary(chat:String?,history:HistoryReader,options:ExwaPrefs.Options,close:()->Unit,access:HistoryReader.DocumentAccess?=null){
    var query by remember(chat){mutableStateOf("")}
    SettingsWindow(close){
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=16.dp)){
            ExwaTopBar("Documents",onBack=close)
            OutlinedTextField(query,{query=it.take(90)},Modifier.fillMaxWidth(),singleLine=true,
                placeholder={Text("Search filenames and captions")},leadingIcon={Icon(Icons.Default.Search,null)},
                trailingIcon={if(query.isNotEmpty())IconButton({query=""}){Icon(Icons.Default.Close,"Clear search")}},
                shape=MaterialTheme.shapes.extraLarge)
            key(chat,query,access){
                val rows=remember{mutableStateListOf<HistoryReader.DocumentRow>()}
                var next by remember{mutableStateOf<HistoryReader.DocumentRow?>(null)}
                var retry by remember{mutableIntStateOf(0)}
                var busy by remember{mutableStateOf(true)}
                var more by remember{mutableStateOf(false)}
                var error by remember{mutableStateOf(false)}
                LaunchedEffect(next,retry){
                    busy=true;error=false
                    try{
                        if(next==null && query.isNotEmpty())delay(220)
                        val page=history.documents(chat,query,next,access)
                        rows.addAll(page)
                        more=page.size==40
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){error=true}
                    finally{busy=false}
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(vertical=14.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    items(rows,key={it.row}){row->
                        val message=row.message
                        Column{
                            Text(TimeFmt.short(message.ts),style=MaterialTheme.typography.labelMedium,
                                modifier=Modifier.padding(bottom=5.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)
                            MediaItem(message,options)
                            val caption=remember(message.meta){runCatching{JSONObject(message.meta).optString("caption")}.getOrDefault("")}
                            if(caption.isNotBlank())Text(caption,Modifier.padding(top=5.dp),style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                    item{
                        Box(Modifier.fillMaxWidth().padding(vertical=20.dp),contentAlignment=Alignment.Center){
                            when{
                                error->TextButton({retry++}){Text("Couldn’t read documents · Retry")}
                                busy->CircularProgressIndicator()
                                rows.isEmpty()->Text(when { query.isNotBlank()->"No matching documents";chat==null->"No documents yet";else->"No documents in this chat" })
                                more->LaunchedEffect(rows.size){next=rows.lastOrNull()}
                            }
                        }
                    }
                }
            }
        }
    }
}
