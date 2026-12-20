package app.orubus.exwa.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.orubus.exwa.data.Message
import org.json.JSONObject

internal data class MessageDetails(val title:String,val label:String,val thumbnail:ByteArray?=null)
private val webAddress=Regex("""https?://[^\s<>]+""",RegexOption.IGNORE_CASE)

// The domain is derived from the visible message. Never fetch a URL merely
// because a sender put it in a preview, and never load arbitrary vCard fields.
internal fun messageDetails(m:Message):MessageDetails?{
    if(m.deleted || m.viewOnce || m.kind !in setOf("contact","location","text"))return null
    val address=if(m.kind=="text")webAddress.find(m.body.take(4096))?.value?:return null else ""
    val meta=runCatching{JSONObject(m.meta)}.getOrNull()?:JSONObject()
    return when(m.kind){
        "contact"->{
            val phone=meta.optString("vcard").take(8192).lineSequence()
                .firstOrNull{it.startsWith("TEL:",true) || it.startsWith("TEL;",true)}
                ?.substringAfter(':')?.trim()?.removePrefix("tel:")
                ?.takeIf{it.length in 3..36 && it.all{c->c in "+0123456789-() "}}
            MessageDetails(m.body.ifBlank{"Contact"},phone?:"Contact card")
        }
        "location"->{
            val lat=meta.optDouble("lat")
            val lon=meta.optDouble("lon")
            val coords=if(lat in -90.0..90.0 && lon in -180.0..180.0)
                String.format(java.util.Locale.ROOT,"%.5f, %.5f",lat,lon) else "Location shared"
            MessageDetails(m.body.ifBlank{"Location"},coords)
        }
        else->{
            val uri=Uri.parse(address)
            val host=uri.host?.takeIf{it.length in 1..253 && it.all{c->c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c=='.' || c=='-'}}?:return null
            if(uri.userInfo!=null || uri.encodedAuthority?.contains('%')!=false || '\\' in address)return null
            val title=meta.optString("linkTitle").take(160).ifBlank{"Link"}
            MessageDetails(host,title,chatThumbnail(m.copy(kind="image"),meta))
        }
    }
}

@Composable
internal fun MessageCard(kind:String,details:MessageDetails,ink:Color){
    Row(Modifier.widthIn(max=272.dp).background(ink.copy(alpha=.075f),RoundedCornerShape(12.dp))
        .padding(10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
        if(details.thumbnail!=null)coil.compose.AsyncImage(details.thumbnail,null,Modifier.size(46.dp),contentScale=ContentScale.Crop)
        else Icon(when(kind){"contact"->Icons.Filled.Person;"location"->Icons.Filled.LocationOn;else->Icons.Filled.Link},
            null,Modifier.size(24.dp),tint=ink)
        Column(Modifier.weight(1f,fill=false)){
            Text(details.title,maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=ink)
            Text(details.label,maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=13.sp,color=ink.copy(alpha=.86f))
        }
    }
}
