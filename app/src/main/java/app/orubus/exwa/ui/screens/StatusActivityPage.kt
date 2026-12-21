package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidModalBottomSheet as ModalBottomSheet

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.text.*
import androidx.compose.ui.semantics.*
import androidx.compose.material.icons.outlined.*
import app.orubus.exwa.ui.theme.LocalCollection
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
    if(posts.isEmpty()){
        LaunchedEffect(Unit){close()}
        return
    }
    val pal=LocalPal.current
    val scaled=androidx.compose.ui.platform.LocalDensity.current.fontScale>1.15f
    val ios=LocalIos.current || LocalCollection.current!=null
    val bg=if(pal.dark)Color(0xff161817) else Color.White
    val strip=if(pal.dark)Color(0xff242625) else Color(0xfff6f5f3)
    var selected by androidx.compose.runtime.saveable.rememberSaveable(start){mutableStateOf(start)}
    val post=posts.firstOrNull{it.id==selected}?:posts.first()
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
    val liveIds by rememberUpdatedState(remember(posts){posts.mapTo(hashSetOf()){it.id}})
    val replyIds by rememberUpdatedState(remember(rows){rows.orEmpty().values.flatten().flatMap{it.replies}.mapTo(hashSetOf()){it.id}})
    LaunchedEffect(Unit){
        launch{while(isActive){delay(25000);update++}}
        CoreBus.events.collect{ev->
            when(ev.optString("event")){
                "status.activity","history.progress","socket.opened"->update++
                "message.update"->{
                    val id=ev.optJSONObject("data")?.optString("id") ?:return@collect
                    if(id in liveIds || id in replyIds)update++
                }
                "message.new"->if(ev.optJSONObject("data")?.toString()?.contains("quoted")==true)update++
            }
        }
    }
    val active=rows?.get(post.id).orEmpty()
    var menu by remember(post.id){mutableStateOf(false)}
    val replies=active.flatMap{person->person.replies.map{person to it}}.sortedByDescending{it.second.time}
    val viewers=active.filter{it.seen>0}.sortedByDescending{it.seen}
    val reactions=active.filter{it.reaction.isNotBlank()}
    val likes=reactions.count{it.reaction.startsWith("❤") || it.reaction.startsWith("💚")}
    val unreported=reactions.filter{it.seen==0L}
    val ctx=LocalContext.current
    val deletionScope=rememberCoroutineScope()
    var confirmDelete by remember(post.id){mutableStateOf(false)}
    var deleting by remember{mutableStateOf(false)}
    if(confirmDelete || deleting){
        AlertDialog(onDismissRequest={if(!deleting)confirmDelete=false},
            title={Text(if(deleting)"Deleting status…" else "Delete this status?")},
            text={
                if(deleting)LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text("This requests removal for everyone you shared it with. People may already have saved a copy.")
            },
            dismissButton={if(!deleting)TextButton(onClick={confirmDelete=false}){Text("Cancel")}},
            confirmButton={if(!deleting)TextButton(onClick={
                if(deleting)return@TextButton
                val id=post.id
                deleting=true
                deletionScope.launch{
                    try{
                        val response=CoreBus.request("status.delete",JSONObject().put("id",id))
                        if(response.optBoolean("ok")){
                            ctx.notice("Status deleted")
                            close()
                        }else ctx.notice(when(response.optString("error")){
                            "Status audience unavailable" -> "Original audience unavailable. Delete this post from the phone that published it."
                            "No reachable contacts","Incomplete status audience" -> "Couldn’t reach everyone. Status kept. Try again later."
                            "Offline" -> "Offline. Reconnect to delete this status."
                            else -> "Deletion unconfirmed. Check your status before retrying."
                        })
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){ctx.notice("Deletion unconfirmed. Check your status before retrying.")}
                    finally{deleting=false;confirmDelete=false}
                }
            }){Text("Delete",color=MaterialTheme.colorScheme.error)}})
    }
    val progress=remember(ctx){StoryProgress(ctx)}
    val mode=remember(post.id,post.ts){progress.audience(post)}
    val audience=mode?.let{StatusPrivacy(it)}?:StatusPrivacy.parse(options.get("statusAudience"))
    val state=rememberLazyListState()
    val small=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<520
    val index=posts.indexOf(post)+(if(ios)1 else 0)
    var showList by remember{mutableStateOf(false)}
    var filter by remember(post.id) { mutableStateOf("All") }
    val choose:(Message)->Unit={if(it.id==post.id)play(it) else selected=it.id}
    val green=if(pal.dark)Color(0xff17d876) else Color(0xff049c59)
    Box(Modifier.fillMaxSize().then(pageEntrance())){
        Column(Modifier.fillMaxSize().background(bg).navigationBarsPadding()){
            Row(Modifier.fillMaxWidth().background(strip).statusBarsPadding().heightIn(min=48.dp),
                horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick=close){Icon(if(ios)Icons.Filled.ChevronLeft else Icons.Filled.Close,"Close",tint=pal.text,modifier=Modifier.size(27.dp))}
                IconButton(onClick={showList=true}){Icon(Icons.Filled.FormatListBulleted,"Choose status",tint=pal.text,modifier=Modifier.size(26.dp))}
            }
            BoxWithConstraints(Modifier.fillMaxWidth().background(strip)){
                val width=if(small)54.dp else (maxWidth*(if(ios).182f else .196f)).coerceIn(62.dp,104.dp)
                val height=if(small)88.dp else width*(if(ios)1.76f else 1.83f)
                val selectedWidth=width*(if(ios)1.11f else 1.16f)
                val selectedHeight=height*(if(ios)1.09f else 1.17f)
                val gap=width*(if(ios).105f else .20f)
                val edge=((maxWidth-selectedWidth)/2).coerceAtLeast(0.dp)
                val dragged by state.interactionSource.collectIsDraggedAsState()
                var manual by remember{mutableStateOf(false)}
                var settled by remember{mutableIntStateOf(0)}
                var positioned by remember{mutableStateOf(false)}
                LaunchedEffect(dragged){
                    if(dragged)manual=true
                    else if(manual){
                        snapshotFlow{state.isScrollInProgress}.first{!it}
                        val info=state.layoutInfo
                        val center=info.viewportSize.width/2-info.beforeContentPadding
                        val nearest=info.visibleItemsInfo.filter{it.key!="add"}.minByOrNull{kotlin.math.abs(it.offset+it.size/2-center)}
                        posts.firstOrNull{it.id==nearest?.key}?.let{selected=it.id}
                        manual=false
                        settled++
                    }
                }
                LaunchedEffect(index,post.id,maxWidth,settled,ios){
                    if(!manual){
                        if(!positioned){state.scrollToItem(index);positioned=true}
                        else state.animateScrollToItem(index)
                    }
                }
                val addTile:@Composable ()->Unit={
                    Box(Modifier.size(width,height).clip(RoundedCornerShape(9.dp))
                        .background(if(pal.dark)Color(0xff454648) else Color.White)
                        .border(.7.dp,pal.text.copy(.15f),RoundedCornerShape(9.dp)).clickable(onClick=add)){
                        Box(Modifier.align(Alignment.Center).offset(y=(-8).dp)){
                            Avatar("Me",width*.52f,imageUrl=photo)
                            Icon(Icons.Filled.Add,null,Modifier.align(Alignment.BottomEnd).size(width*.24f)
                                .background(green,CircleShape),tint=if(pal.dark)Color.Black else Color.White)
                        }
                        Text("Add status",Modifier.align(Alignment.BottomCenter).padding(bottom=6.dp),color=pal.text,
                            fontSize=with(androidx.compose.ui.platform.LocalDensity.current){(width*.157f).toSp()},lineHeight=13.sp,maxLines=1,textAlign=TextAlign.Center)
                    }
                }
                LazyRow(Modifier.fillMaxWidth().height(selectedHeight+if(small)4.dp else 16.dp),state=state,
                    contentPadding=PaddingValues(horizontal=edge),horizontalArrangement=Arrangement.spacedBy(gap),
                    verticalAlignment=Alignment.CenterVertically){
                    if(ios)item("add"){addTile()}
                    items(posts,key={it.id}){m->
                        val chosen=m.id==post.id
                        val preview=storyCover(m,refresh)
                        val people=rows?.get(m.id).orEmpty()
                        val count=people.count{it.seen>0}
                        val reacted=people.any{it.reaction.startsWith("❤") || it.reaction.startsWith("💚")}
                        val countText=if(rows==null || error || count==0 && people.isNotEmpty())"–" else count.toString()
                        Box(Modifier.size(if(chosen)selectedWidth else width,if(chosen)selectedHeight else height)
                            .clip(RoundedCornerShape(8.dp)).background(storyColor(m))
                            .semantics{this.selected=chosen}
                            .clickable(onClickLabel=if(chosen)"Play status" else "Show views and replies"){choose(m)}){
                            if(preview!=null)coil.compose.AsyncImage(preview,"Status at "+clockText(m.ts),Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
                            else Text(m.body.ifBlank{"Status"},Modifier.align(Alignment.Center).padding(6.dp),color=Color.White,fontSize=11.sp,
                                lineHeight=14.sp,maxLines=if(small)3 else 6,textAlign=TextAlign.Center,overflow=TextOverflow.Ellipsis)
                            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.84f))))
                                .padding(start=5.dp,top=12.dp,bottom=5.dp,end=5.dp),verticalAlignment=Alignment.CenterVertically){
                                Icon(Icons.Outlined.Visibility,"Views",Modifier.size(16.dp),tint=Color.White)
                                Text(" "+countText,Modifier.weight(1f),color=Color.White,fontSize=12.sp,maxLines=1,fontWeight=FontWeight.SemiBold)
                                if(reacted)Icon(Icons.Filled.Favorite,"Liked",Modifier.size(15.dp),tint=Color(0xff17d876))
                            }
                        }
                    }
                    if(!ios)item("add"){addTile()}
                }
            }
            Canvas(Modifier.fillMaxWidth().height(10.dp).background(strip)){
                val center=size.width/2
                drawPath(androidx.compose.ui.graphics.Path().apply{moveTo(center-size.height,size.height);lineTo(center,0f);lineTo(center+size.height,size.height);this.close()},bg)
            }
            Row(Modifier.fillMaxWidth().padding(start=8.dp,end=3.dp).heightIn(min=if(ios)50.dp else 66.dp),
                horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f,false).clip(CircleShape).background(strip).border(.5.dp,pal.text.copy(if(ios).18f else .03f),CircleShape)
                    .clickable(onClickLabel="Privacy for future statuses",onClick=privacy).padding(horizontal=10.dp,vertical=if(ios)5.dp else 9.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Icon(if(audience.mode=="except")Icons.Filled.PersonRemove else Icons.Outlined.Person,"Status privacy",Modifier.size(16.dp),tint=pal.text)
                    Text("  "+audience.label.removeSuffix("…"),color=pal.text,fontSize=14.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Box{
                    IconButton(onClick={menu=true}){Icon(if(ios)Icons.Filled.MoreHoriz else Icons.Filled.MoreVert,"Status options",tint=pal.text)}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        DropdownMenuItem(text={Text("View status")},onClick={menu=false;play(post)})
                        listOf("All","Views","Likes","Reactions","Replies").forEach { mode ->
                            DropdownMenuItem(text={Text(mode)}, trailingIcon={if(filter==mode) Icon(Icons.Filled.Check,"Selected")},
                                onClick={menu=false; filter=mode})
                        }
                        HorizontalDivider()
                        DropdownMenuItem(text={Text("Refresh views")},onClick={menu=false;update++})
                        DropdownMenuItem(text={Text("Privacy for future statuses")},onClick={menu=false;privacy()})
                        if(post.fromMe && !post.deleted && !post.viewOnce){
                            HorizontalDivider()
                            DropdownMenuItem(text={Text("Delete status",color=MaterialTheme.colorScheme.error)},
                                leadingIcon={Icon(Icons.Filled.Delete,null,tint=MaterialTheme.colorScheme.error)},
                                onClick={menu=false;confirmDelete=true})
                        }
                    }
                }
            }
            HorizontalDivider(color=pal.text.copy(.10f),thickness=.5.dp)
            val personRow:@Composable (HistoryReader.Interaction,HistoryReader.StatusAnswer?,Boolean)->Unit={event,reply,likeOnly->
                val person=contactById[event.thread]?:contactById[event.peer]
                val name=labels[event.thread]?:labels[event.peer]?:person?.name?:HistoryReader.title(event.peer,"")
                val time=reply?.time?:event.seen
                val size=if(ios)34.dp else 40.dp
                val open={chat(person?.id?:event.thread)}
                Row(Modifier.fillMaxWidth().clickable(onClick=open).padding(horizontal=if(ios)8.dp else 16.dp),verticalAlignment=Alignment.CenterVertically){
                    Box{
                        ChatAvatar(person?:Chat(event.thread,name,"",0,0),size)
                        if(reply==null && event.reaction.isNotEmpty()){
                            Box(Modifier.align(Alignment.BottomEnd).offset(3.dp,3.dp).background(bg,CircleShape).padding(1.dp)){
                                if(event.reaction.startsWith("❤") || event.reaction.startsWith("💚"))
                                    Icon(Icons.Filled.Favorite,"Liked",Modifier.size(16.dp),tint=Color(0xff14cf6d))
                                else Text(event.reaction.take(8),fontSize=14.sp,lineHeight=16.sp)
                            }
                        }
                    }
                    Spacer(Modifier.width(if(ios)8.dp else 14.dp))
                    Column(Modifier.weight(1f)){
                        Row(Modifier.fillMaxWidth().heightIn(min=if(ios)44.dp else 68.dp).padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(name,color=pal.text,fontSize=if(!ios)16.sp else if(scaled)13.sp else 15.sp,fontWeight=if(ios)FontWeight.Normal else FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                                if(reply!=null){
                                    Text(reply.preview,color=if(ios)pal.textDim else pal.text,fontSize=if(ios)13.sp else 15.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    if(!ios && time>0)Text(clockText(time),color=pal.textDim,fontSize=12.sp)
                                }
                                else if(!ios && !likeOnly)Text(android.text.format.DateUtils.getRelativeTimeSpanString(time,System.currentTimeMillis(),60000L).toString(),
                                    color=pal.textDim,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            if(ios && time>0){
                                Text(if(android.text.format.DateUtils.isToday(time))" today " else " yesterday ",color=pal.textDim,fontSize=if(scaled)10.sp else 12.sp)
                                Text(clockText(time),color=pal.text,fontSize=if(scaled)11.sp else 12.sp)
                            }else if(!ios)Icon(Icons.Outlined.Chat,"Open conversation",Modifier.size(21.dp),tint=pal.text)
                        }
                        if(ios)HorizontalDivider(color=pal.text.copy(.14f),thickness=.5.dp)
                    }
                }
            }
            if(filter!="All")TextButton(onClick={filter="All"},modifier=Modifier.padding(start=8.dp)){
                Text(filter+"   ·   Show all")
            }
            key(post.id,filter){
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(bottom=28.dp)){
                    fun heading(n:Int,single:String,multiple:String){
                        item{Text("$n "+if(n==1)single else multiple,Modifier.padding(start=16.dp,top=16.dp,bottom=6.dp),color=pal.textDim,fontSize=15.sp,fontWeight=FontWeight.Medium)}
                    }
                    if(error)item{TextButton(onClick={update++}){Text("Couldn’t refresh views. Retry")}}
                    else if(rows==null)item{LoadingRows("Contacts",4)}
                    else if(active.isEmpty())item{Text("No views or replies reported yet",Modifier.padding(18.dp),color=pal.textDim,fontSize=15.sp)}
                    if(filter=="Likes" || filter=="Reactions"){
                        val matches=reactions.filter{val heart=it.reaction.startsWith("❤") || it.reaction.startsWith("💚")
                            heart==(filter=="Likes")}
                        heading(matches.size,if(filter=="Likes")"like" else "reaction",filter.lowercase())
                        items(matches,key={"reaction:"+it.peer}){personRow(it,null,it.seen==0L)}
                        return@LazyColumn
                    }
                    if(filter=="Replies" && replies.isEmpty() && active.isNotEmpty())heading(0,"reply","replies")
                    if(filter!="Views"){
                    if(replies.isNotEmpty())heading(replies.size,"reply","replies")
                    items(replies,key={"reply:"+it.first.peer+":"+it.second.id}){(person,reply)->personRow(person,reply,false)}
                    }
                    if(filter=="Replies")return@LazyColumn
                    if(viewers.isNotEmpty() && (!ios || replies.isNotEmpty() || reactions.isNotEmpty()))item{
                        val summary=listOf(viewers.size to "view",likes to "like",reactions.size-likes to "reaction")
                            .filter{it.first>0}.joinToString("  ·  "){(n,label)->"$n $label"+if(n==1)"" else "s"}
                        Text(summary,Modifier.padding(start=16.dp,top=16.dp,bottom=6.dp),color=pal.textDim,fontSize=15.sp,fontWeight=FontWeight.Medium)
                    }
                    items(viewers,key={"view:"+it.peer}){personRow(it,null,false)}
                    if(filter=="All"){
                    if(unreported.isNotEmpty())heading(unreported.size,"reaction without a view receipt","reactions without view receipts")
                    items(unreported,key={"like:"+it.peer}){personRow(it,null,true)}
                    }
                    if(active.isNotEmpty() && viewers.isEmpty())item{
                        Text("No view receipts received for this status.",Modifier.padding(16.dp),color=pal.textDim,fontSize=13.sp)
                    }
                    if(ios)item{
                        Row(Modifier.fillMaxWidth().padding(horizontal=9.dp,vertical=16.dp),horizontalArrangement=Arrangement.Center){
                        Icon(Icons.Filled.Lock,null,Modifier.padding(top=3.dp,end=3.dp).size(12.dp),tint=pal.textDim)
                        Text(buildAnnotatedString{
                            append("Your statuses are ")
                            withStyle(SpanStyle(color=green)){append("end-to-end encrypted")}
                            append(". They will disappear after 24 hours.")
                        },Modifier.weight(1f,false),color=pal.textDim,fontSize=if(scaled)10.sp else 12.sp,lineHeight=15.sp,textAlign=TextAlign.Center)
                        }
                    }
                }
            }
        }
        if(showList)AlertDialog(onDismissRequest={showList=false},title={Text("My status")},text={
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=340.dp)){
                itemsIndexed(posts,key={_,m->m.id}){i,m->
                    Row(Modifier.fillMaxWidth().clickable{showList=false;selected=m.id}.padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Text((i+1).toString()+"   "+clockText(m.ts)+"   "+m.body.ifBlank{"Status"},Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(m.id==post.id)Icon(Icons.Filled.Check,"Selected")
                    }
                }
            }
        },confirmButton={TextButton(onClick={showList=false;add()}){Text("Add status")}})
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
