package app.orubus.exwa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.os.Build
import app.orubus.exwa.data.Message
import app.orubus.exwa.ui.screens.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Synthetic pixels and messages only. No gallery, camera, or linked account. */
internal suspend fun verifyStickerEdits(ctx:Context)=withContext(Dispatchers.Default){
    val a=Message("a","status@broadcast",false,10L,"first","status",deleted=true,sender="101@lid")
    val b=a.copy(id="b",ts=20L,body="second")
    val current=listOf(b,a)
    check(retainedSelection(current,setOf(b.storyKey()),100L)=="second")
    check(retainedSelection(current,setOf(a.storyKey(),b.storyKey()),100L)=="first\n\nsecond")
    check(runCatching{retainedSelection(current,setOf(a.storyKey(),"missing"),100L)}.isFailure)
    check(runCatching{retainedSelection(current,setOf(a.storyKey()),86400010L)}.isFailure)
    check(runCatching{retainedSelection(listOf(a.copy(viewOnce=true)),setOf(a.storyKey()),100L)}.isFailure)
    check(studioTransform(400f,200f,Cut(),0,false)==StudioTransform(1f,1f,0f,0f))
    val cut=Cut(.25f,.125f,.75f,.625f)
    check(studioTransform(400f,200f,cut,1,true).let{it.sx==-1f && it.sy==4f && it.x==-100f && it.y==0f})
    check(studioTransform(400f,200f,Cut(.5f,0f,1f,1f),0,false)==StudioTransform(2f,1f,-200f,0f))
    val writer=AnimatedSticker.Writer(3)
    val bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
    try{
        bitmap.eraseColor(Color.RED)
        writer.add(encodeSticker(bitmap),80)
        bitmap.eraseColor(Color.BLUE)
        writer.add(encodeSticker(bitmap),120)
    }finally{bitmap.recycle()}
    val source=writer.finish()
    check(AnimatedSticker.animated(source))
    check(AnimatedSticker.edit(source,UploadEdit())===source)
    val edit=UploadEdit(mirror=true,turns=1,cut=Cut(0f,.25f,1f,.75f))
    check(runCatching{AnimatedSticker.edit(source.copyOf(31),edit)}.isFailure)
    val output=AnimatedSticker.edit(source,edit)
    check(AnimatedSticker.animated(output))
    fun le(at:Int,size:Int)=(0 until size).sumOf{(output[at+it].toInt() and 255) shl (8*it)}
    check(le(42,2)==3)
    var offset=44
    for(ms in listOf(80,120)){
        check(String(output,offset,4,Charsets.US_ASCII)=="ANMF")
        check(le(offset+20,3)==ms)
        val n=le(offset+4,4)
        offset+=8+n+(n and 1)
    }
    check(offset==output.size)
    if(Build.VERSION.SDK_INT>=28)check(StickerMedia.decode(ctx,output) is Animatable)
}
