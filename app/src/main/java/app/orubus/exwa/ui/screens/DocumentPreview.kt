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
    val note:String="",val picture:Boolean=false)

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
        if(type=="zip")return formatted(entries.take(500).joinToString("\n"){it.name.take(256)},"Archive contents",entries.size>500)
        val keys=when(type){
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
            require(!raw.contains("<!DOCTYPE",true) && !raw.contains("<!ENTITY",true))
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
                    XmlPullParser.TEXT->if(capture || type in setOf("odt","ods","odp")){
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

internal fun documentPreview(file:File,type:String):DocumentPreview=when(type){
    "pdf"->readPdf(file){DocumentPreview(pages=it.pageCount.also{n->require(n>0)})}
    "txt","csv","md","json","log","xml","html","tsv","rtf"->{
        val text=file.inputStream().bufferedReader().use{reader->
            val chars=CharArray(TEXT_LIMIT+1)
            var n=0
            while(n<chars.size){
                val count=reader.read(chars,n,chars.size-n)
                if(count<=0)break
                n+=count
            }
            String(chars,0,n)
        }
        require('\u0000' !in text)
        formatted(text,"")
    }
    "docx","pptx","xlsx","odt","ods","odp","zip"->archivePreview(file,type)
    "png","jpg","jpeg","webp","gif"->DocumentPreview(picture=true)
    else->DocumentPreview(note="Preview unavailable for this file type")
}
