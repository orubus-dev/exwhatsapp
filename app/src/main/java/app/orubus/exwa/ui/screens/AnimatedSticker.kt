package app.orubus.exwa.ui.screens

import android.graphics.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Animated WebP, per https://developers.google.com/speed/webp/docs/riff_container
 * Decode just one patch at a time. Composite partial frames before applying the
 * user's edits, then replace each complete output frame without residual pixels.
 * Malformed or over-budget input must never silently become a still sticker. */
internal object AnimatedSticker {
    private const val BUDGET=4*1024*1024
    private data class Chunk(val name:String,val start:Int,val end:Int)
    private fun ByteArray.num(pos:Int,n:Int):Int {
        var v=0
        for(i in 0 until n)v=v or ((this[pos+i].toInt() and 255) shl (8*i))
        return v
    }
    private fun ByteArray.tag(pos:Int)=String(this,pos,4,Charsets.US_ASCII)
    fun animated(data:ByteArray?)=data!=null && data.size>=30 && data.tag(0)=="RIFF" &&
        data.tag(8)=="WEBP" && data.tag(12)=="VP8X" && (data[20].toInt() and 2)!=0
    private fun ByteArray.chunks(offset:Int,limit:Int):List<Chunk>{
        val list=ArrayList<Chunk>()
        var pos=offset
        while(pos<limit){
            require(limit-pos>=8 && list.size<512)
            val n=num(pos+4,4)
            require(n in 0..limit-pos-8)
            list.add(Chunk(tag(pos),pos+8,pos+8+n))
            pos+=8+n+(n and 1)
        }
        require(pos==limit)
        return list
    }
    private fun ByteArrayOutputStream.number(value:Int,count:Int){
        repeat(count){write(value ushr (8*it))}
    }
    private fun ByteArrayOutputStream.chunk(name:String,data:ByteArray){
        write(name.toByteArray(Charsets.US_ASCII));number(data.size,4);write(data)
        if(data.size%2!=0)write(0)
    }
    private fun header(flags:Int,w:Int,h:Int)=ByteArrayOutputStream().apply{
        number(flags,4);number(w-1,3);number(h-1,3)
    }.toByteArray()
    private fun webp(content:ByteArray)=ByteArrayOutputStream().apply{
        write("RIFF".toByteArray());number(content.size+4,4);write("WEBP".toByteArray());write(content)
    }.toByteArray()
    private fun ByteArray.picture(from:Int,to:Int):ByteArray{
        val blocks=chunks(from,to).filter{it.name=="ALPH" || it.name=="VP8 " || it.name=="VP8L"}
        require(blocks.map{it.name} in listOf(listOf("ALPH","VP8 "),listOf("VP8 "),listOf("VP8L")))
        return ByteArrayOutputStream().apply{
            for(block in blocks)chunk(block.name,this@picture.copyOfRange(block.start,block.end))
        }.toByteArray()
    }

    internal class Writer(loops:Int){
        private val content=ByteArrayOutputStream().apply{
            chunk("VP8X",header(0x12,512,512))
            chunk("ANIM",ByteArrayOutputStream().apply{number(0,4);number(loops,2)}.toByteArray())
        }
        fun add(frame:ByteArray,ms:Int){
            val body=ByteArrayOutputStream().apply{
                number(0,3);number(0,3);number(511,3);number(511,3)
                number(ms,3);write(2)
                write(frame.picture(12,frame.size))
            }.toByteArray()
            require(content.size()+body.size<=BUDGET)
            content.chunk("ANMF",body)
        }
        fun finish()=webp(content.toByteArray())
    }

    suspend fun edit(data:ByteArray,edit:UploadEdit):ByteArray {
        require(animated(data))
        if(!edit.changed)return data
        require(data.size<=BUDGET && data.num(4,4)==data.size-8 && data.num(16,4)==10)
        val w=data.num(24,3)+1
        val h=data.num(27,3)+1
        require(w in 1..1024 && h in 1..1024)
        val chunks=data.chunks(12,data.size)
        val animation=chunks.single{it.name=="ANIM"}.also{require(it.end-it.start==6)}
        val frames=chunks.filter{it.name=="ANMF"}
        require(frames.size in 1..240 && w*h*frames.size<=64000000)
        val writer=Writer(data.num(animation.start+4,2))
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try{
            val canvas=Canvas(bitmap)
            val replace=Paint().apply{xfermode=PorterDuffXfermode(PorterDuff.Mode.SRC)}
            for(frame in frames){
                currentCoroutineContext().ensureActive()
                val a=frame.start
                require(frame.end-a>=16)
                val x=data.num(a,3)*2
                val y=data.num(a+3,3)*2
                val pw=data.num(a+6,3)+1
                val ph=data.num(a+9,3)+1
                val ms=data.num(a+12,3)
                val flags=data.num(a+15,1)
                require(x+pw<=w && y+ph<=h && flags in 0..3)
                val patch=data.picture(a+16,frame.end)
                val packed=webp(ByteArrayOutputStream().apply{
                    if(patch.tag(0)=="ALPH")chunk("VP8X",header(0x10,pw,ph))
                    write(patch)
                }.toByteArray())
                val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
                BitmapFactory.decodeByteArray(packed,0,packed.size,opts)
                require(opts.outWidth==pw && opts.outHeight==ph)
                opts.inJustDecodeBounds=false
                val decoded=requireNotNull(BitmapFactory.decodeByteArray(packed,0,packed.size,opts))
                try{
                    canvas.drawBitmap(decoded,x.toFloat(),y.toFloat(),if(flags and 2==2)replace else null)
                }finally{decoded.recycle()}
                val rendered=applyPhoto(bitmap,edit)
                try{writer.add(encodeSticker(rendered),ms)}finally{rendered.recycle()}
                if(flags and 1==1){
                    canvas.save()
                    canvas.clipRect(x,y,x+pw,y+ph)
                    canvas.drawColor(0,PorterDuff.Mode.CLEAR)
                    canvas.restore()
                }
            }
        }finally{bitmap.recycle()}
        return writer.finish()
    }
}
