package app.orubus.exwa.ui.screens

import java.io.InputStream
import java.time.*
import java.util.zip.ZipInputStream

/** Reads Android and bracketed WhatsApp transcripts in the phone's local time.
 * Retain only recent text. A date that has two plausible readings needs review. */
internal object ExportTranscript {
    data class Line(val time:Long,val author:String,val body:String,val attachment:String?=null)
    data class Preview(val lines:List<Line>,val dayFirst:Boolean,val ambiguous:Boolean)
    private val stamp=Regex("""^\[?(\d{1,2})[./-](\d{1,2})[./-](\d{2,4}),?\s+(\d{1,2}):(\d\d)(?::\d\d)?\s*([ap]\.?\s?m\.?)?(?:\]\s*|\s+-\s+)(.*)$""",RegexOption.IGNORE_CASE)
    private val omitted=Regex("""^(?:<media omitted>|(?:image|audio|video|document|sticker|contact card|gif|media) omitted|(?:you deleted|this message was deleted)(?: this message)?\.?|.*<attached: .*>|.*\(file attached\))$""",RegexOption.IGNORE_CASE)
    private val marks=Regex("[\u200e\u200f\ufeff\u202a-\u202e\u2066-\u2069]")
    fun read(input:InputStream):String{
        val stream=input.buffered()
        stream.mark(4)
        val zip=stream.read()==80 && stream.read()==75
        stream.reset()
        val text=if(zip) ZipInputStream(stream).also{
            val entry=requireNotNull(it.nextEntry)
            require(!entry.isDirectory && entry.name.endsWith(".txt",true))
        } else stream
        return text.bufferedReader(Charsets.UTF_8).use { reader->
            val buf=CharArray(8192)
            buildString{
                while(true){
                    val n=reader.read(buf)
                    if(n<0)break
                    require(length+n<=8*1024*1024)
                    append(buf,0,n)
                }
            }
        }
    }
    fun parse(raw:String,now:Long,order:Boolean?=null,zone:ZoneId=ZoneId.systemDefault()):Preview{
        fun clean(s:String)=marks.replace(s,"").replace('\u202f',' ').replace('\u00a0',' ')
        var dayFirst=order
        if(dayFirst==null)for(line in raw.lineSequence().take(100000)){
            val m=stamp.matchEntire(clean(line))?.groupValues ?: continue
            if(m[1].toInt()>12 || m[2].toInt()>12){dayFirst=m[1].toInt()>12;break}
        }
        val result=ArrayList<Line>()
        val body=StringBuilder()
        var author=""
        var time=0L
        fun flush(){
            if(author.isEmpty() || body.length>16384)return
            val value=body.toString().trim()
            val first=value.substringBefore('\n').trim()
            val file=when{
                first.endsWith("(file attached)",true)->first.dropLast(15).trim()
                first.startsWith("<attached: ",true) && first.endsWith(">")->first.drop(11).dropLast(1).trim()
                else->null
            }
            if(file!=null){
                require(result.size<50000)
                if(file.isNotEmpty() && '/' !in file && 92.toChar() !in file)
                    result.add(Line(time,author,value.substringAfter('\n',"").trim(),file))
            }else if(value.isNotEmpty() && !omitted.matches(value)){
                require(result.size<50000)
                result.add(Line(time,author,value))
            }
        }
        for((index,line) in raw.lineSequence().withIndex()){
            require(index<200000)
            val m=stamp.matchEntire(clean(line))?.groupValues
            if(m==null){
                if(author.isNotEmpty() && body.length<=16384)body.append('\n').append(line)
                continue
            }
            flush()
            author=""
            body.clear()
            val item=m[7]
            val split=item.indexOf(": ")
            if(split !in 1..180)continue
            var hour=m[4].toInt()
            if(m[6].isNotEmpty()){
                if(hour !in 1..12)continue
                hour=hour%12+if(m[6].startsWith("p",true))12 else 0
            }
            val day=if(dayFirst!=false)1 else 2
            time=try{LocalDateTime.of(m[3].toInt()+if(m[3].length==2)2000 else 0,
                m[3-day].toInt(),m[day].toInt(),hour,m[5].toInt()).atZone(zone).toInstant().toEpochMilli()}
            catch(_:DateTimeException){continue}
            if(time !in (now-30*86400000L)..(now+60000L))continue
            author=item.substring(0,split).trim()
            body.append(item.substring(split+2))
        }
        flush()
        return Preview(result.sortedBy{it.time},dayFirst!=false,dayFirst==null)
    }
}
