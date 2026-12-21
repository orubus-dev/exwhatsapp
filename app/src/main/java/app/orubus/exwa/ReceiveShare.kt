package app.orubus.exwa

import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.net.Uri
import android.os.Bundle
import app.orubus.exwa.ui.screens.notice

/** Forward only explicitly granted streams, never a sender's nested intent or local file path. */
class ReceiveShare:Activity(){
    @Suppress("DEPRECATION")
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        runCatching {
            require(intent.action in listOf(Intent.ACTION_SEND,Intent.ACTION_SEND_MULTIPLE))
            val text=intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            val streams=when(intent.action){
                Intent.ACTION_SEND_MULTIPLE->intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                else->listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            }.ifEmpty{intent.clipData?.let{clip->(0 until clip.itemCount).mapNotNull{clip.getItemAt(it).uri}}.orEmpty()}.distinct()
            require(text.isNotBlank() || streams.isNotEmpty())
            val next=Intent(this,Accounts.activity(Accounts.current(this))).setAction(SHARE_REVIEW)
                .putExtra(Intent.EXTRA_TEXT,text)
            streams.forEach {uri->
                require(uri.scheme=="content" && !uri.authority.isNullOrBlank() &&
                    uri.authority?.substringAfterLast('@')!=packageName+".fileprovider")
                require(checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED)
                if(next.clipData==null)next.clipData=ClipData.newRawUri("Shared media",uri)
                else next.clipData!!.addItem(ClipData.Item(uri))
            }
            startActivity(next.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }.onFailure{notice("Couldn’t read the shared item. Try sharing it again from its original app.")}
        finish()
    }
}
internal const val SHARE_REVIEW="app.orubus.exwa.REVIEW_INCOMING"
internal data class IncomingShare(val text:String,val streams:List<Uri>)

internal fun Intent.reviewShare(host:Activity):IncomingShare?=runCatching {
    if(action!=SHARE_REVIEW)return null
    val text=getStringExtra(Intent.EXTRA_TEXT).orEmpty()
    val streams=clipData?.let{clip->(0 until clip.itemCount).map{requireNotNull(clip.getItemAt(it).uri)}}.orEmpty()
    require(streams.all{it.scheme=="content" && it.authority?.substringAfterLast('@')!=host.packageName+".fileprovider" &&
        host.checkUriPermission(it,android.os.Process.myPid(),android.os.Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED})
    require(text.isNotBlank() || streams.isNotEmpty())
    IncomingShare(text,streams)
}.getOrNull()
