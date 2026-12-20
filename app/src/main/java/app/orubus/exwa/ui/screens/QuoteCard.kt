package app.orubus.exwa.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.*
import app.orubus.exwa.call.CallWire
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun quoteSummary(message:Message?,seconds:Int):String{
    if(message==null)return "Original message unavailable"
    if(message.deleted)return "Message deleted"
    if(message.viewOnce)return "View once"
    val label=when(message.kind){
        "image"->"Photo"
        "video"->"Video"
        "document"->"Document"
        "sticker"->"Sticker"
        "location","live_location"->"Location"
        "contact","contacts"->"Contact"
        "ptt"->"Voice message"
        "audio"->"Audio"
        else->return HistoryReader.preview(message.kind,message.body,false,false)
    }
    val time=if(seconds>0 && message.kind in setOf("ptt","audio","video"))
        " ("+(seconds/60)+":"+(seconds%60).toString().padStart(2,'0')+")" else ""
    val caption=message.body.trim().takeIf{it.isNotBlank()}?.let{" · "+it}.orEmpty()
    return label+time+caption
}

// The sender may include a tiny preview as part of the reply itself. This
// model is for display only. A tap must still resolve a live, permitted post.
internal fun replyCard(reply:Message,ref:JSONObject?):Message? {
    if(reply.deleted || reply.viewOnce || ref?.optBoolean("status")!=true || !CallWire.direct(reply.chatId))return null
    val card=ref.optJSONObject("card")?:return null
    val kind=card.optString("kind").takeIf{it in setOf("image","video","text")}?:return null
    val text=card.optString("text").take(256)
    val meta=JSONObject().put("mimetype",kind+"/preview").put("cardOnly",true)
    val thumb=card.optString("thumbnail")
    if(kind!="text" && thumb.length in 1..45000)meta.put("thumbnail",thumb)
    if(text.isBlank() && !meta.has("thumbnail"))return null
    return Message("reply-"+reply.id,"status@broadcast",!reply.fromMe,reply.ts,text,"status",meta=meta.toString())
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun QuoteCard(source:Message?,name:String,ink:Color,modifier:Modifier=Modifier,open:(()->Unit)?=null,hold:(()->Unit)?=null){
    val status=source?.chatId=="status@broadcast" || (source==null && name.endsWith(" • Status"))
    val q=remember(source){
        if(source?.kind!="status")source else {
            val type=runCatching{JSONObject(source.meta).optString("mimetype").substringBefore('/')}.getOrNull()
            source.copy(kind=when(type){"image","video","audio"->type;else->"text"})
        }
    }
    val ctx=LocalContext.current
    val lightInk=ink.luminance()>.5f
    val accent=if(status){
        if(q?.fromMe==true || q==null && name.startsWith("You •")) {
            if(lightInk)Color(0xffffa081) else Color(0xff993918)
        }else if(lightInk)Color.White else Color(0xff005696)
    }else if(q?.fromMe==true){
        if(lightInk)Color(0xff7be7cd) else Color(0xff006a56)
    }else if(lightInk)Color(0xffd5c5ff) else Color(0xff56409a)
    val allowed=q!=null && !q.deleted && !q.viewOnce
    val meta=remember(q?.meta,allowed){if(allowed)runCatching{JSONObject(q?.meta.orEmpty())}.getOrNull() else null}
    val poster=allowed && (q?.kind=="image" || q?.kind=="video")
    val posters=LocalPosters.current
    val preview by produceState<Any?>(null,q?.id,q?.chatId,q?.meta,poster){
        value=null
        if(!poster || meta==null)return@produceState
        if(meta.optBoolean("cardOnly")){
            value=chatThumbnail(q,meta)
            return@produceState
        }
        if(status && source!=null){
            value=withContext(Dispatchers.IO){StoryArtwork.get(source)?:StoryArtwork.read(ctx,source)}
            if(value!=null)return@produceState
        }
        value=chatThumbnail(q,meta)
        val local=withContext(Dispatchers.IO){
            val file=StickerMedia.cached(ctx,q,meta) ?:return@withContext null
            if(q.kind=="video")runCatching{if(posters==null)videoStill(file) else posters.get(file)}.getOrNull() else file
        }
        if(local!=null)value=local
    }
    val icon=if(status && !poster && q?.kind!="audio")Icons.Filled.DataUsage else if(!allowed)null else when(q?.kind){
        "image"->Icons.Filled.Photo
        "video"->Icons.Filled.Videocam
        "audio"->Icons.Filled.MusicNote
        "ptt"->Icons.Filled.Mic
        "location","live_location"->Icons.Filled.LocationOn
        "contact","contacts"->Icons.Filled.Person
        "sticker"->Icons.Filled.StickyNote2
        "text"->if(q.body.contains("https://") || q.body.contains("http://"))Icons.Filled.Link else null
        "document"->Icons.Filled.Description
        else->null
    }
    Row(modifier.then(if(status)Modifier.width(IntrinsicSize.Max) else Modifier).clip(RoundedCornerShape(if(status)14.dp else 11.dp)).background(Color.Black.copy(if(lightInk).16f else .054f))
        .then(if(open!=null)Modifier.combinedClickable(
            onClickLabel="Go to quoted message",onClick=open,onLongClickLabel="Message actions",onLongClick=hold)else Modifier)
        .height(IntrinsicSize.Min),verticalAlignment=Alignment.CenterVertically){
        Spacer(Modifier.width(if(status)3.dp else 4.dp).fillMaxHeight().background(accent))
        Column(Modifier.weight(1f,fill=status).heightIn(min=if(status)56.dp else 0.dp).padding(horizontal=9.dp,vertical=5.dp),
            verticalArrangement=Arrangement.Center){
            Text(name,color=accent,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            Row(verticalAlignment=Alignment.CenterVertically){
                if(icon!=null)Icon(icon,if(status)when(q?.kind){
                    "video"->"Video status"
                    "image"->"Photo status"
                    "audio"->"Voice status"
                    else->"Status"
                }else null,Modifier.padding(end=4.dp).size(16.dp),tint=ink.copy(.74f))
                val summary=when{
                    status && q==null->"Status no longer available"
                    status && allowed && q?.body?.isNotBlank()==true->q.body.trim().replace('\n',' ')
                    else->quoteSummary(q,meta?.optInt("seconds")?:0)
                }
                Text(summary,color=ink.copy(.80f),
                    fontSize=13.sp,lineHeight=17.sp,maxLines=if(poster || status)1 else 2,overflow=TextOverflow.Ellipsis)
            }
        }
        if(preview!=null)coil.compose.AsyncImage(preview,"Quoted "+q?.kind,
            Modifier.width(if(status)46.dp else 53.dp).fillMaxHeight(),contentScale=ContentScale.Crop)
    }
}
