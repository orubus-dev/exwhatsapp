package app.orubus.exwa.ui.screens

import kotlinx.coroutines.flow.first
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

@Composable
internal fun StatusActivityPage(posts:List<Message>,start:String,reader:HistoryReader,options:ExwaPrefs.Options,
    excluded:Set<String>,prefs:ExwaPrefs,contacts:List<Chat>,photo:String,refresh:Int,
    close:()->Unit,add:()->Unit,privacy:()->Unit,chat:(String)->Unit,play:(Message)->Unit){
    val pal=LocalPal.current
    val bg=if(pal.dark)Color(0xff171918) else pal.bg
    val strip=if(pal.dark)Color(0xff242625) else pal.pill
    var selected by remember(start){mutableStateOf(start)}
    val post=posts.firstOrNull{it.id==selected}?:posts.last()
    val contactById=remember(contacts){contacts.associateBy{HistoryReader.base(it.id)}}
    var rows by remember(excluded,options){mutableStateOf<Map<String,List<HistoryReader.Interaction>>?>(null)}
    var labels by remember(excluded,options){mutableStateOf(emptyMap<String,String>())}
    var error by remember{mutableStateOf(false)}
    var update by remember{mutableIntStateOf(0)}
    LaunchedEffect(posts,excluded,options,refresh,update){
        try{
            val data=reader.activity(posts,excluded,options,System.currentTimeMillis())
            rows=data
            error=false
            val ids=data.values.flatten().flatMap{listOf(it.peer,it.thread)}.toSet()
            labels=runCatching{reader.people(ids,prefs)}.getOrDefault(emptyMap())
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    LaunchedEffect(Unit){
        launch{while(isActive){delay(25000);update++}}
        CoreBus.events.collect{ev->
            when(ev.optString("event")){
                "status.activity","message.update","history.progress"->update++
                "message.new"->if(ev.optJSONObject("data")?.toString()?.contains("quoted")==true)update++
            }
        }
    }
    val active=rows?.get(post.id).orEmpty()
    var menu by remember(post.id){mutableStateOf(false)}
    val state=rememberLazyListState()
    val density=androidx.compose.ui.platform.LocalDensity.current
    val small=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<520
    val cardWidth=if(small)74.dp else 94.dp
    LaunchedEffect(post.id,posts.size,small){
        val index=posts.indexOf(post)+1
        val viewport=snapshotFlow{state.layoutInfo.viewportSize.width}.first{it>0}
        val center=(viewport-with(density){cardWidth.roundToPx()})/2
        state.animateScrollToItem(index,-center.coerceAtLeast(0))
    }
    Box(Modifier.fillMaxSize().then(pageEntrance())){
        Column(Modifier.fillMaxSize().background(bg).systemBarsPadding()){
            Row(Modifier.fillMaxWidth().background(strip).heightIn(min=50.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick=close){Icon(Icons.Filled.ChevronLeft,"Back",tint=pal.text,modifier=Modifier.size(32.dp))}
                Text("Status activity",Modifier.weight(1f),fontWeight=FontWeight.SemiBold,fontSize=17.sp,textAlign=TextAlign.Center,color=pal.text)
                IconButton(onClick=add){Icon(Icons.Filled.Add,"New status",tint=pal.text)}
            }
            LazyRow(Modifier.fillMaxWidth().background(strip),state=state,contentPadding=PaddingValues(horizontal=18.dp,vertical=12.dp),
                horizontalArrangement=Arrangement.spacedBy(9.dp),verticalAlignment=Alignment.CenterVertically){
                item("add"){
                    Column(Modifier.size(cardWidth,if(small)95.dp else 153.dp).clip(RoundedCornerShape(11.dp))
                        .background(pal.text.copy(.14f)).clickable(onClick=add).padding(6.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                        Box{Avatar("Me",if(small)34.dp else 50.dp,imageUrl=photo)
                            Icon(Icons.Filled.Add,null,Modifier.align(Alignment.BottomEnd).size(20.dp).background(Color(0xff16c873),CircleShape),tint=Color.Black)}
                        Spacer(Modifier.height(if(small)6.dp else 22.dp))
                        Text("Add status",color=pal.text,fontSize=13.sp,lineHeight=15.sp,maxLines=2,textAlign=TextAlign.Center)
                    }
                }
                items(posts,key={it.id}){m->
                    val chosen=m.id==post.id
                    val preview=storyCover(m,refresh)
                    val people=rows?.get(m.id).orEmpty()
                    Box(Modifier.size(cardWidth,(if(small)95.dp else 153.dp)+(if(chosen)14.dp else 0.dp))
                        .clip(RoundedCornerShape(11.dp)).background(storyColor(m)).clickable{
                            if(chosen)play(m) else selected=m.id
                        }){
                        if(preview!=null)coil.compose.AsyncImage(preview,null,Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
                        else Text(m.body.ifBlank{"Status"},Modifier.align(Alignment.Center).padding(7.dp),color=Color.White,fontSize=12.sp,
                            lineHeight=15.sp,maxLines=if(small)3 else 6,textAlign=TextAlign.Center,overflow=TextOverflow.Ellipsis)
                        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.86f))))
                            .padding(start=7.dp,top=22.dp,bottom=6.dp,end=7.dp),verticalAlignment=Alignment.CenterVertically){
                            Icon(Icons.Filled.Visibility,"Views",Modifier.size(17.dp),tint=Color.White)
                            Text(if(rows==null)" –" else " "+people.count{it.seen>0},color=Color.White,fontSize=13.sp,fontWeight=FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            if(people.any{it.reaction.isNotBlank()})Icon(Icons.Filled.Favorite,"Liked",Modifier.size(15.dp),tint=Color(0xff21d477))
                        }
                    }
                }
            }
            Canvas(Modifier.fillMaxWidth().height(10.dp).background(strip)){
                val center=state.layoutInfo.visibleItemsInfo.firstOrNull{it.key==post.id}?.let{it.offset+it.size/2f+state.layoutInfo.beforeContentPadding}?:return@Canvas
                drawPath(androidx.compose.ui.graphics.Path().apply{moveTo(center-size.height,size.height);lineTo(center,0f);lineTo(center+size.height,size.height);this.close()},bg)
            }
            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp,top=6.dp,bottom=4.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f,false).clip(CircleShape).background(strip).clickable(onClick=privacy).padding(horizontal=11.dp,vertical=7.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Filled.People,"Status privacy",Modifier.size(18.dp),tint=pal.text)
                    Text("  "+StatusPrivacy.parse(options.get("statusAudience")).label,color=pal.text,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }

                Box{
                    IconButton(onClick={menu=true}){Icon(Icons.Filled.MoreHoriz,"Status options",tint=pal.text)}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        DropdownMenuItem(text={Text("View status")},onClick={menu=false;play(post)})
                        DropdownMenuItem(text={Text("Refresh activity")},onClick={menu=false;update++})
                        DropdownMenuItem(text={Text("Status privacy")},onClick={menu=false;privacy()})
                    }
                }
            }
            HorizontalDivider(color=pal.text.copy(.10f))
            key(post.id){
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(bottom=28.dp)){
                    if(error)item{TextButton(onClick={update++}){Text("Couldn’t refresh activity. Retry")}}
                    else if(rows==null)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                    else if(active.isEmpty())item{Text("No views or replies reported yet",Modifier.padding(18.dp),color=pal.textDim,fontSize=15.sp)}
                    items(active,key={it.peer}){event->
                        val person=contactById[event.thread]?:contactById[event.peer]
                        val name=labels[event.thread]?:labels[event.peer]?:person?.name?:HistoryReader.title(event.peer,"")
                        val time=maxOf(event.seen,event.replied)
                        Row(Modifier.fillMaxWidth().clickable{chat(person?.id?:event.thread)}.padding(start=11.dp,end=12.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            if(person==null)Avatar(name,40.dp,event.peer.hashCode()) else ChatAvatar(person,40.dp)
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)){
                                Row(Modifier.fillMaxWidth().heightIn(min=54.dp).padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f)){
                                        Text(name,color=pal.text,fontSize=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        if(event.replied>0)Text(if(event.seen>0)"Replied · Viewed "+clockText(event.seen) else "Replied",color=pal.textDim,fontSize=12.sp)
                                    }
                                    if(event.reaction.isNotEmpty())Text(event.reaction.take(8),Modifier.padding(horizontal=3.dp))
                                    if(time>0){
                                        Text(if(android.text.format.DateUtils.isToday(time))" today " else " yesterday ",color=pal.textDim,fontSize=12.sp)
                                        Text(clockText(time),color=pal.text,fontSize=13.sp)
                                    }
                                }
                                HorizontalDivider(color=pal.text.copy(.10f),thickness=.5.dp)
                            }
                        }
                    }
                    item{Column(Modifier.fillMaxWidth().padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Icon(Icons.Filled.Lock,null,Modifier.size(14.dp),tint=pal.textDim)
                        Text("Statuses disappear after 24 hours. Only shared views are counted.",color=pal.textDim,fontSize=13.sp,lineHeight=18.sp,textAlign=TextAlign.Center)
                    }}
                }
            }
        }
    }
}

internal fun clockText(t:Long)=android.text.format.DateFormat.format("h:mm a",t).toString()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RevisionSheet(item:Message,reader:HistoryReader,close:()->Unit){
    val pal=LocalPal.current
    val prior by produceState<List<HistoryReader.Revision>?>(null,item.id,item.body){
        value=runCatching{reader.versions(item.chatId,item.id)}.getOrDefault(emptyList())
    }
    ModalBottomSheet(onDismissRequest=close,containerColor=pal.bg){
        Text("Edit history",Modifier.padding(horizontal=20.dp,vertical=6.dp),fontWeight=FontWeight.Bold,fontSize=20.sp,color=pal.text)
        LazyColumn(Modifier.fillMaxWidth().weight(1f,false),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            item{
                Text("Current",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold)
                Text(item.body,color=pal.text,modifier=Modifier.padding(vertical=8.dp))
            }
            val versions=prior
            if(versions==null)item{LinearProgressIndicator()}
            else if(versions.isEmpty())item{Text("No earlier version was saved on this device.",color=pal.textDim)}
            else itemsIndexed(versions){i,v->
                HorizontalDivider(color=pal.text.copy(.12f))
                Text((if(i==versions.lastIndex)"Earliest saved" else "Edited")+" · "+android.text.format.DateFormat.format("MMM d, h:mm a",v.time),
                    color=pal.textDim,fontSize=13.sp,modifier=Modifier.padding(top=10.dp))
                Text(v.body,color=pal.text,modifier=Modifier.padding(vertical=7.dp))
            }
        }
    }
}
