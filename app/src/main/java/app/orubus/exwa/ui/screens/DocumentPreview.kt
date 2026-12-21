package app.orubus.exwa.ui.screens

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.util.zip.ZipFile
import kotlin.math.roundToInt

internal data class DocumentPreview(val pages:Int=0,val rows:List<String> = emptyList(),
    val note:String="",val picture:Boolean=false,val playable:Boolean=false)

internal fun <T> readPdf(file:File,block:(PdfRenderer)->T):T =
    ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use(block)
    }

internal fun pdfPage(file:File,index:Int,limit:Int):Bitmap=readPdf(file){pdf->
    pdf.openPage(index).use {page->
        require(page.width>0 && page.height>0)
        val scale=limit.coerceIn(96,2200).toDouble()/maxOf(page.width,page.height)
        val bmp=Bitmap.createBitmap((page.width*scale).roundToInt().coerceAtLeast(1),
            (page.height*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bmp
    }
}

private const val TEXT_LIMIT=256*1024
private const val XML_LIMIT=2*1024*1024
private const val LINE_LIMIT=5000

private fun formatted(content:String,note:String,truncated:Boolean=false):DocumentPreview{
    val rows=content.take(TEXT_LIMIT).lineSequence().flatMap { line->
        if(line.isEmpty())sequenceOf("") else line.chunkedSequence(600)
    }.take(LINE_LIMIT+1).toList()
    val clipped=truncated || content.length>TEXT_LIMIT || rows.size>LINE_LIMIT
    return DocumentPreview(rows=rows.take(LINE_LIMIT),note=when{
        clipped->"Partial preview · Save for the full file"
        content.isBlank()->"No readable text"
        else->note
    })
}

// Read only the text parts. Never extract files, follow links, run macros or load external resources.
private fun archivePreview(file:File,type:String):DocumentPreview {
    require(file.length() in 1..(64L*1024*1024))
    ZipFile(file).use { z ->
        require(z.size()<=10000)
        val entries=z.entries().asSequence().filterNot{it.isDirectory}.toList()
        val format=when{
            type=="zip"->"zip"
            z.getEntry("word/document.xml")!=null->"docx"
            z.getEntry("xl/workbook.xml")!=null->"xlsx"
            z.getEntry("ppt/presentation.xml")!=null->"pptx"
            z.getEntry("META-INF/container.xml")!=null->"epub"
            z.getEntry("content.xml")!=null && type!="bin"->"odt"
            type in setOf("docx","pptx","xlsx","epub")->type
            else->"zip"
        }
        if(format=="zip")return formatted(entries.take(500).joinToString("\n"){it.name.take(256)},"Archive contents",entries.size>500)
        val keys=when(format){
            "epub"->entries.map{it.name}.filter{it.substringAfterLast('.').lowercase() in setOf("xhtml","html","htm")}
            "docx"->listOf("word/document.xml")
            "pptx"->entries.map{it.name}.filter{it.matches(Regex("ppt/slides/slide[0-9]+\\.xml"))}
                .sortedBy{it.substringAfterLast("slide").substringBefore('.').toIntOrNull()?:0}
            "xlsx"->listOf("xl/sharedStrings.xml")+entries.map{it.name}.filter{it.matches(Regex("xl/worksheets/sheet[0-9]+\\.xml"))}.sorted()
            else->listOf("content.xml")
        }
        val out=StringBuilder()
        val shared=ArrayList<String>()
        var remaining=XML_LIMIT
        var clipped=keys.size>64
        for(name in keys.take(64)){
            val item=z.getEntry(name)?:continue
            if(item.size !in 1L..remaining.toLong()){clipped=true;break}
            val raw=z.getInputStream(item).use { stream->
                val bytes=ByteArray(item.size.toInt())
                java.io.DataInputStream(stream).readFully(bytes)
                bytes.toString(Charsets.UTF_8)
            }
            remaining-=item.size.toInt()
            if(format!="epub")require(!raw.contains("<!DOCTYPE",true) && !raw.contains("<!ENTITY",true))
            if(format=="epub"){
                out.append(plainMarkup(raw)).append('\n')
                if(out.length>TEXT_LIMIT){clipped=true;break}
                continue
            }
            val parser=Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
            parser.setInput(StringReader(raw))
            var depth=0
            var indexed=false
            var capture=false
            val strings=name=="xl/sharedStrings.xml"
            val entry=StringBuilder()
            if(!strings && out.isNotEmpty())out.append('\n')
            while(parser.next()!=XmlPullParser.END_DOCUMENT){
                when(parser.eventType){
                    XmlPullParser.START_TAG->{
                        require(++depth<=96)
                        when(parser.name){
                            "c"->indexed=parser.getAttributeValue(null,"t")=="s"
                            "t","v"->capture=true
                            "br","line-break"->out.append('\n')
                            "tab"->out.append("    ")
                        }
                    }
                    XmlPullParser.TEXT->if(capture || format=="odt"){
                        val text=parser.text.orEmpty()
                        if(strings)entry.append(text)
                        else if(indexed)out.append(text.toIntOrNull()?.let{shared.getOrNull(it)}?:"")
                        else out.append(text)
                    }
                    XmlPullParser.END_TAG->{
                        depth--
                        when(parser.name){
                            "si"->{require(shared.size<50000); shared.add(entry.toString());entry.clear()}
                            "t","v"->capture=false
                            "c"->{indexed=false;out.append("    ")}
                            "p","row","tr"->out.append('\n')
                        }
                    }
                }
                if(out.length>TEXT_LIMIT){clipped=true;break}
            }
            if(clipped && out.length>TEXT_LIMIT)break
        }
        return formatted(out.toString(),"Text preview",clipped)
    }
}

// Strip tags without a WebView or Android's URL/image span machinery. Never dereference
// resources in an attachment. Bound output and use a single pass even on malformed tags.
private fun plainMarkup(raw:String):String {
    val text=StringBuilder()
    var tag=-1
    for(i in raw.indices){
        val c=raw[i]
        when {
            c=='<'->tag=i
            c=='>' && tag>=0->{
                val key=raw.substring(tag+1,minOf(tag+16,i)).substringBefore(' ').lowercase()
                if(key in blockTags)text.append('\n')
                tag=-1
            }
            tag<0->text.append(c)
        }
        if(text.length>TEXT_LIMIT)break
    }
    return text.toString().replace("&lt;","<").replace("&gt;",">").replace("&nbsp;"," ")
        .replace("&quot;","\"").replace("&#39;","'").replace("&amp;","&").trim()
}
private val blockTags=setOf("br","br/","/p","/li","/div","/tr","/h1","/h2","/h3","/h4","/h5","/h6")

private val pictures=setOf("jpeg","jpg","webp","png","bmp","heic","heif","avif","gif","ico","dng","jpe","jfif","wbmp")
private val recordings=setOf("mp4","mp3","m4a","ogg","wav","mkv","webm","m4v","opus","oga","ogv","aac","flac","amr","mov","3gp","3gpp")
private val packages=setOf("zip","docx","pptx","xlsx","epub","odt","ods","odp","odg","ott","ots","otp",
    "docm","dotx","dotm","xlsm","xltx","xltm","pptm","ppsx","potx","pages","numbers","key","cbz")

// A sender may attach a document as generic octet-stream, or without an extension.
// Use positive signatures before falling back to suffixes and conservative text detection.
internal fun documentPreview(file:File,type:String):DocumentPreview {
    val head=ByteArray(minOf(file.length(),32L).toInt())
    file.inputStream().use { java.io.DataInputStream(it).readFully(head) }
    val magic=head.toString(Charsets.ISO_8859_1)
    val kind=when{
        magic.startsWith("%PDF-")->"pdf"
        magic.startsWith("PK\u0003\u0004")->if(type in packages)type else "bin"
        magic.startsWith("\u00ff\u00d8\u00ff") || magic.startsWith("\u0089PNG") ||
            magic.startsWith("GIF8") || magic.startsWith("WEBP",8)->"jpg"
        magic.startsWith("ftyp",4)->if(magic.drop(8).take(4) in setOf("heic","heix","mif1","avif","avis"))"heic" else "mp4"
        magic.startsWith("OggS") || magic.startsWith("fLaC") || magic.startsWith("ID3") ||
            magic.startsWith("WAVE",8)->"ogg"
        else->type.lowercase()
    }
    return when{
        kind=="pdf"->readPdf(file){DocumentPreview(pages=it.pageCount.also{n->require(n>0)})}
        kind in pictures->DocumentPreview(picture=true)
        kind in recordings->DocumentPreview(playable=true)
        kind in packages || magic.startsWith("PK\u0003\u0004")->archivePreview(file,kind)
        else->{
            val encoding=if(magic.startsWith("\u00ff\u00fe") || magic.startsWith("\u00fe\u00ff"))
                Charsets.UTF_16 else Charsets.UTF_8
            val text=file.inputStream().bufferedReader(encoding).use{reader->
                val chars=CharArray(TEXT_LIMIT+1)
                var n=0
                while(n<chars.size){
                    val count=reader.read(chars,n,chars.size-n)
                    if(count<=0)break
                    n+=count
                }
                String(chars,0,n).removePrefix("\uFEFF")
            }
            when{
                text.isEmpty()->DocumentPreview(note="This file is empty.")
                '\u0000' in text || text.count{it=='\ufffd' || it<' ' && !it.isWhitespace()}>text.length/100->
                    DocumentPreview(note="This file needs a compatible viewer.")
                text.startsWith("{\\rtf")->formatted(plainRtf(text),"Text preview",text.length>TEXT_LIMIT)
                kind in setOf("htm","html","xhtml")->formatted(plainMarkup(text),"Text preview",text.length>TEXT_LIMIT)
                else->formatted(text,if(kind=="bin")"Text preview" else "")
            }
        }
    }
}

// Bounded RTF text pass. Skip private destinations, embedded objects and binary payloads.
private val rtfHidden=setOf("fonttbl","colortbl","stylesheet","info","pict","object","header","footer","listtable","fldinst","generator")
private fun plainRtf(source:String):String {
    val result=StringBuilder()
    val hidden=BooleanArray(97)
    var depth=0
    var i=0
    while(i<source.length && result.length<TEXT_LIMIT){
        val c=source[i++]
        when(c){
            '{'->{require(depth<hidden.lastIndex);hidden[depth+1]=hidden[depth];depth++}
            '}'->{require(depth>0);depth--}
            '\r','\n'->Unit
            '\\'->{
                if(i==source.length)break
                val symbol=source[i++]
                if(!symbol.isLetter()){
                    when(symbol){
                        '*'->hidden[depth]=true
                        '{','}','\\'->if(!hidden[depth])result.append(symbol)
                        '~'->if(!hidden[depth])result.append(' ')
                        '\''->if(i+2<=source.length){
                            if(!hidden[depth])source.substring(i,i+2).toIntOrNull(16)?.let{result.append(it.toChar())}
                            i+=2
                        }
                    }
                    continue
                }
                val start=i-1
                while(i<source.length && source[i].isLetter())i++
                val word=source.substring(start,i)
                val number=i
                if(source.getOrNull(i)=='-')i++
                while(i<source.length && source[i].isDigit())i++
                val value=source.substring(number,i).toIntOrNull()
                if(source.getOrNull(i)==' ')i++
                when {
                    word=="bin"->i+=(value?:0).coerceIn(0,source.length-i)
                    word in rtfHidden->hidden[depth]=true
                    hidden[depth]->Unit
                    word=="par" || word=="line"->result.append('\n')
                    word=="tab"->result.append("    ")
                    word=="u" && value!=null->{
                        result.append(value.toChar())
                        if(source.getOrNull(i)=='?')i++
                    }
                }
            }
            else->if(!hidden[depth])result.append(c)
        }
    }
    return result.toString().trim()
}
