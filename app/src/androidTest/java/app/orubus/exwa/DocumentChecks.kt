package app.orubus.exwa

import android.content.Context
import android.graphics.pdf.PdfDocument
import app.orubus.exwa.ui.screens.documentPreview
import app.orubus.exwa.ui.screens.DocumentZoom
import app.orubus.exwa.ui.screens.readerChunkEnd
import app.orubus.exwa.ui.screens.MicrosoftReader
import androidx.compose.ui.geometry.Offset
import app.orubus.exwa.ui.screens.pdfPage
import app.orubus.exwa.ui.screens.documentSuffix
import app.orubus.exwa.ui.screens.documentIntent
import app.orubus.exwa.ui.screens.GalleryWallpaper
import app.orubus.exwa.data.Message
import java.io.File
import java.util.zip.*

internal fun checkDocumentViewer(ctx:Context) {
    val long="a".repeat(599)+"📚"+" tail".repeat(250)
    val parts=mutableListOf<String>()
    var start=0
    while(start<long.length){
        val end=readerChunkEnd(long,start)
        check(end>start && end-start<=600 && !long[end-1].isHighSurrogate())
        parts.add(long.substring(start,end))
        start=end
    }
    check(parts.joinToString("")==long)
    val token="synthetic-test-only".repeat(3)
    check(!MicrosoftReader.valid("eastus.example.org","en-US-JennyNeural",token))
    check(!MicrosoftReader.valid("eastus","en-US-'Neural",token))
    check(!MicrosoftReader.valid("eastus","en-US-JennyNeural",""))
    val ssml=MicrosoftReader("eastus","en-US-JennyNeural",token).ssml("One & <two>",1.5f,.8f)
    check("&amp;" in ssml && "&lt;two" in ssml && "+50%" in ssml && "-20%" in ssml && token !in ssml)
    val textZoom=DocumentZoom(true)
    textZoom.update(99f,Offset(2f,2f))
    check(textZoom.scale==3f && textZoom.offset==Offset.Zero)
    textZoom.update(-20f)
    check(textZoom.scale==.75f)
    val zoom=DocumentZoom(false)
    zoom.update(9f,Offset(3f,-3f))
    check(zoom.scale==5f && zoom.offset==Offset(2f,-2f))
    zoom.update(Float.NaN)
    check(zoom.scale==5f)
    zoom.update(2f)
    check(zoom.offset==Offset(.5f,-.5f))
    zoom.update(1f)
    check(zoom.offset==Offset.Zero && zoom.scale==1f)
    val file=File.createTempFile("exwa-check",".tmp",ctx.cacheDir)
    try{
        val pdf=PdfDocument()
        try{
            repeat(2){i->
                val page=pdf.startPage(PdfDocument.PageInfo.Builder(200,400,i+1).create())
                page.canvas.drawColor(if(i==0)android.graphics.Color.BLUE else android.graphics.Color.RED)
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        }finally{pdf.close()}
        check(documentPreview(file,"pdf").pages==2)
        check(documentPreview(file,"bin").pages==2)
        val second=pdfPage(file,1,400)
        check(second.width==200 && second.height==400 && second.getPixel(100,100)==android.graphics.Color.RED)
        second.recycle()
        file.writeText("Testing\n"+"x".repeat(512*1024))
        check(documentPreview(file,"txt").let{it.note.startsWith("Partial") && it.rows.first()=="Testing"})
        check(runCatching{documentPreview(file,"pdf")}.isFailure)
        fun zip(path:String,xml:String)=ZipOutputStream(file.outputStream()).use {z->
            z.putNextEntry(ZipEntry(path));z.write(xml.toByteArray());z.closeEntry()
        }
        zip("word/document.xml","<w:p xmlns:w='example'><w:t>Project notes</w:t></w:p>")
        check(documentPreview(file,"docx").rows.first()=="Project notes")
        check(documentPreview(file,"zip").rows.single()=="word/document.xml")
        zip("content.xml","<!DOCTYPE foo><p>Invalid</p>")
        check(runCatching{documentPreview(file,"odt")}.isFailure)
        check(documentPreview(file,"bin").note.isNotBlank())
        zip("text/index.xhtml","<!DOCTYPE html><body><p>Hello &amp; welcome</p></body>")
        check(documentPreview(file,"epub").rows.first()=="Hello & welcome")
        file.writeText("Unicode text",Charsets.UTF_16)
        check(documentPreview(file,"bin").rows.single()=="Unicode text")
        file.writeText("""{\rtf1{\fonttbl Hidden}Notes\par Second line}""")
        check(documentPreview(file,"rtf").rows==listOf("Notes","Second line"))
        file.writeText("simple,table")
        check(documentPreview(file,"custom").rows.single()=="simple,table")
        file.writeBytes(byteArrayOf(0,100,64,0))
        check(documentPreview(file,"custom").rows.isEmpty())
        val item=Message("check","test",false,0,"Notes","document",meta="""{"fileName":"Notes.ods"}""")
        check(documentSuffix(item)=="ods")
        check(documentSuffix(item.copy(meta="""{"fileName":"test.apk"}"""))=="bin")
        check(documentSuffix(item.copy(meta="""{"fileName":"test.x/../"}"""))=="bin")
        check(documentSuffix(item.copy(meta="""{"mimetype":"application/pdf"}"""))=="pdf")
        val folder=ctx.cacheDir.resolve(Accounts.scoped("playback")).apply{mkdirs()}
        val shared=File.createTempFile("preview",".bin",folder)
        try{
            shared.writeText("sample")
            val intent=documentIntent(ctx,item,shared)
            check(intent.data?.scheme=="content")
            check(intent.flags==android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            check(runCatching{documentIntent(ctx,item.copy(viewOnce=true),shared)}.isFailure)
            check(runCatching{documentIntent(ctx,item,file)}.isFailure)
            val bitmap=android.graphics.Bitmap.createBitmap(160,240,android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.YELLOW)
            shared.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}
            bitmap.recycle()
            check(documentPreview(shared,"bin").picture)
            val imported=kotlinx.coroutines.runBlocking {
                GalleryWallpaper.importPhoto(ctx,requireNotNull(intent.data),Accounts.slot)
            }
            val saved=requireNotNull(GalleryWallpaper.file(ctx,imported))
            try{
                shared.delete()
                val copy=requireNotNull(android.graphics.BitmapFactory.decodeFile(saved.path))
                check(copy.height>copy.width && android.graphics.Color.green(copy.getPixel(0,0))>230)
                copy.recycle()
            }finally{saved.delete()}
        }finally{shared.delete()}
        val key="gallery-"+java.util.UUID.randomUUID()
        check(GalleryWallpaper.file(ctx,key,1)!=GalleryWallpaper.file(ctx,key,2))
        check(GalleryWallpaper.file(ctx,"gallery-../other")==null)
    }finally{file.delete()}
}
