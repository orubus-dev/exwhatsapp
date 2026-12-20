package app.orubus.exwa.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.orubus.exwa.data.Message
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.ui.components.Avatar
import app.orubus.exwa.ui.theme.LocalPal
import org.json.JSONObject

private val memberId=Regex("""[0-9]{1,20}@(lid|s\.whatsapp\.net)""")
private val mentionEnd=Regex("""(?<![\p{L}\p{N}_@])@([^\s@]{0,40})$""")
private val wireToken=Regex("""(?<![\p{L}\p{N}_])@([0-9]{1,20})(?::[0-9]{1,5})?(?:@(lid|s\.whatsapp\.net))?(?![\p{L}\p{N}_@])""")
internal fun memberAddress(id:String)=memberId.matches(id)
internal fun mentionQuery(text:String)=mentionEnd.find(text.takeLast(44))?.groupValues?.get(1)

// A group author can be a linked-device ID while the saved contact is a phone ID.
// Limit suggestions to known authors. Do not pull the entire address book into this list.
internal fun groupMentionNames(
    authors:Map<String,String>,contacts:Map<String,String>,aliases:Map<String,String>,
    hidden:Set<String>,concealed:(String)->Boolean
):Map<String,String> {
    val reverse=aliases.entries.associate{HistoryReader.base(it.value) to HistoryReader.base(it.key)}
    fun visible(id:String)=id !in hidden && !concealed(id)
    fun clean(text:String?):String?=text?.substringBefore('\n')?.trim()?.take(100)
        ?.takeIf{HistoryReader.usefulName(it) && !it.endsWith("@g.us") && it!="Participant"}
    return buildMap {
        authors.forEach{(raw,value)->
            val id=HistoryReader.base(raw)
            val linked=aliases[id]?.let(HistoryReader::base) ?: reverse[id]
            if(!memberAddress(id) || !visible(id) || linked!=null && !visible(linked))return@forEach
            val local=clean(value.substringBefore("  ~"))?.takeUnless{it.startsWith('~')}
            val profile=clean(value.substringAfter("  ~").removePrefix("~"))
            val label=local ?: clean(contacts[id]) ?: linked?.let{clean(contacts[it])} ?: profile ?: "Participant"
            put(id,label.removePrefix("~").trim().ifEmpty{"Participant"})
        }
    }
}

// Only explicit selections become notifications. Free text and email addresses stay literal.
internal fun encodeMentions(text:String,selected:Map<String,String>):Pair<String,List<String>>{
    if(selected.isEmpty())return text to emptyList()
    val ids=linkedSetOf<String>()
    val choices=selected.filter{(label,id)->label.isNotBlank() && memberAddress(id)}
        .keys.sortedByDescending{it.length}
    if(choices.isEmpty())return text to emptyList()
    val pattern=Regex("""(?<![\p{L}\p{N}_])@("""+choices.joinToString("|"){Regex.escape(it)}+""")(?![\p{L}\p{N}_])""")
    val result=pattern.replace(text){
        val id=selected.getValue(it.groupValues[1])
        ids+=id
        "@"+id.substringBefore('@')
    }
    return result to ids.toList()
}

internal fun mentionText(msg:Message,participants:Map<String,String>,open:(String)->Unit):AnnotatedString{
    if(!msg.chatId.endsWith("@g.us") || msg.viewOnce || msg.deleted || '@' !in msg.body ||
        msg.body.length>16000 || "mentions" !in msg.meta)return styledText(msg.body)
    val array=runCatching{JSONObject(msg.meta).optJSONArray("mentions")}.getOrNull()?:return styledText(msg.body)
    val allowed=(0 until minOf(256,array.length())).map{array.optString(it)}.map(HistoryReader::base)
        .filter(::memberAddress).groupBy{it.substringBefore('@')}
    val formatted=styledText(msg.body)
    return buildAnnotatedString {
        var start=0
        for(m in wireToken.findAll(formatted.text)){
            val matches=allowed[m.groupValues[1]]?:continue
            val domain=m.groupValues[2]
            val id=matches.firstOrNull{domain.isEmpty() || it.endsWith("@"+domain)}?:continue
            append(formatted.subSequence(start,m.range.first))
            val name=participants[id]
            if(name==null)append("@Participant")
            else withLink(LinkAnnotation.Clickable(id,TextLinkStyles(style=SpanStyle(fontWeight=FontWeight.Bold,
                textDecoration=androidx.compose.ui.text.style.TextDecoration.Underline))){open(id)}){append("@$name")}
            start=m.range.last+1
        }
        append(formatted.subSequence(start,formatted.length))
    }
}

@Composable
internal fun MentionList(query:String,people:Map<String,String>,pick:(String,String)->Unit){
    val names=people.values.groupingBy{it}.eachCount()
    val matches=people.entries.filter{it.value.contains(query,true) || it.key.substringBefore('@').startsWith(query)}
        .sortedBy{it.value.lowercase()}
    if(matches.isEmpty())return
    val pal=LocalPal.current
    Surface(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),
        shape=RoundedCornerShape(20.dp),color=pal.surface,shadowElevation=4.dp){
        LazyColumn(Modifier.heightIn(max=180.dp)){
            items(matches,key={it.key}){entry->
                Row(Modifier.fillMaxWidth().clickable{pick(entry.key,entry.value)}.padding(horizontal=14.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Avatar(entry.value,36.dp)
                    val label=if((names[entry.value]?:0)>1)entry.value+" · "+entry.key.substringBefore('@').takeLast(4) else entry.value
                    Text(label,Modifier.padding(start=12.dp),fontSize=16.sp,color=pal.text,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
        }
    }
}
