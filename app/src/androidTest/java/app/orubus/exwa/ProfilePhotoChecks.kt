package app.orubus.exwa

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.orubus.exwa.ui.screens.chatThumbnail
import app.orubus.exwa.ui.screens.forwardPayload
import app.orubus.exwa.ui.screens.portraitPreview
import app.orubus.exwa.ui.screens.shareablePortrait

internal fun verifyProfilePhotoActions(){
    val url="https://pps.whatsapp.net/profile"
    check(shareablePortrait(url,url,false))
    check(!shareablePortrait(null,url,false))
    check(!shareablePortrait(url,url,true))
    check(!shareablePortrait(url,url+"/thumb",false))
    for(source in listOf("file:///portrait.jpg","content://com.android.contacts/1",
        "http://pps.whatsapp.net/image","https://pps.whatsapp.net.example.org/image",
        "https://attacker@pps.whatsapp.net/file","https://example.org/icon")){
        check(!shareablePortrait(source,source,false))
    }
    val bitmap=Bitmap.createBitmap(384,192,Bitmap.Config.ARGB_8888)
    try{
        val photo=portraitPreview(bitmap)
        val payload=forwardPayload(photo)
        check(payload.getString("kind")=="image" && payload.getString("mime")=="image/jpeg")
        check(payload.getInt("width")==384 && payload.getInt("height")==192)
        check(listOf("jid","url","chatId","file","sender","to","mediaKey").none{payload.has(it)})
        val jpeg=checkNotNull(chatThumbnail(photo,payload))
        val thumb=checkNotNull(BitmapFactory.decodeByteArray(jpeg,0,jpeg.size))
        try{check(thumb.width==96 && thumb.height==48)}finally{thumb.recycle()}
        check(!bitmap.isRecycled)
    }finally{bitmap.recycle()}
}
