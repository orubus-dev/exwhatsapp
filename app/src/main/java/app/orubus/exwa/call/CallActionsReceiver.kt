package app.orubus.exwa.call

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.CoreBus
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.data.HistoryReader
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject

// This receiver runs in the corresponding account UI process. The notification
// holds an opaque call ID only. Resolve both chat and offer from private history.
open class CallActionsReceiver:BroadcastReceiver() {
    companion object {
        private const val DECLINE="app.orubus.exwa.decline."
        fun decline(ctx:Context,id:String):PendingIntent{
            val target=when(Accounts.slot){
                2->SecondCallActions::class.java
                3->ThirdCallActions::class.java
                else->CallActionsReceiver::class.java
            }
            return PendingIntent.getBroadcast(ctx,Accounts.slot,Intent(ctx,target).setAction(DECLINE+id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        }
    }
    override fun onReceive(context:Context,intent:Intent){
        val action=intent.action?.takeIf{it.startsWith(DECLINE)} ?:return
        val id=action.removePrefix(DECLINE)
        if(!id.matches(Regex("[0-9a-f]{32}")))return
        val result=goAsync()
        val ctx=context.applicationContext
        CoroutineScope(Dispatchers.IO).launch{
            try {
                withTimeout(8000L){
                    val pointer=CallInbox.load(ctx) ?:return@withTimeout
                    if(!pointer.optBoolean("ring") || pointer.optString("call")!=id)return@withTimeout
                    val chat=pointer.getString("chat")
                    val prefs=ExwaPrefs(ctx)
                    val options=prefs.options.first()
                    if(!prefs.linked.first() || prefs.appLock.first() || options.concealed(chat) ||
                        !options.on("calls",default=true))return@withTimeout
                    val hidden=options.privateAuthors(prefs.vaultChats.first()){
                        prefs.localMatches.first()+prefs.phoneAliases.first()
                    } ?:return@withTimeout
                    if(HistoryReader.base(chat) in hidden)return@withTimeout
                    if(pointer.has("nativeId")){
                        if(!CallInbox.claim(id))return@withTimeout
                        CallInbox.dismiss(ctx,id)
                        check(CoreBus.request("calls.reject",JSONObject().put("id",pointer.getString("nativeId"))).optBoolean("ok"))
                        return@withTimeout
                    }
                    val offer=HistoryReader(ctx).incoming(chat,pointer.getString("id")) ?:return@withTimeout
                    if(offer.id!=id || offer.kind!="offer" || !CallInbox.claim(id))return@withTimeout
                    CallInbox.dismiss(ctx,id)
                    val text=CallWire("decline",id,offer.video).encode()
                    check(CoreBus.request("messages.send",JSONObject().put("to",chat).put("text",text)).optBoolean("ok"))
                }
            }catch(_:Exception){
                withContext(Dispatchers.Main){
                    Toast.makeText(ctx,"Couldn’t confirm the call was declined.",Toast.LENGTH_SHORT).show()
                }
            }finally{result.finish()}
        }
    }
}

class SecondCallActions:CallActionsReceiver()
class ThirdCallActions:CallActionsReceiver()
