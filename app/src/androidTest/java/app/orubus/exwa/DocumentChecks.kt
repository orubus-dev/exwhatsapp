package app.orubus.exwa

import android.content.Context
import android.graphics.pdf.PdfDocument
import app.orubus.exwa.ui.screens.documentPreview
import app.orubus.exwa.ui.screens.pdfPage
import java.io.File
import java.util.zip.*

internal fun checkDocumentViewer(ctx:Context) {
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
    }finally{file.delete()}
}
