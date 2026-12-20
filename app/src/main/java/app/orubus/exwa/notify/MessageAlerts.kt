package app.orubus.exwa.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.lifecycle.lifecycleScope
import app.orubus.exwa.Accounts
import app.orubus.exwa.R
import app.orubus.exwa.data.*
import app.orubus.exwa.ui.screens.MuteDuration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal object MessageAlerts {
    val pendingChat=MutableStateFlow<String?>(null)
    private val group get()=Accounts.scoped("messages-group")
    private val summary get()=Accounts.scoped("messages-summary")
    private fun key(chat:String)=java.security.MessageDigest.getInstance("SHA-256").digest(chat.toByteArray()).joinToString(""){"%02x".format(it)}
    internal fun threadTag(chat:String)=Accounts.scoped("thread-"+key(chat))
    private fun owner(ctx:Context)=Accounts.profiles(ctx).firstOrNull{it.number==Accounts.slot && it.linked}?.fingerprint
    private fun Context.manager()=getSystemService(NotificationManager::class.java)
    // NotificationManager publishes asynchronously. Use the just-submitted
    // card until Android acknowledges it so rapid replies keep their authors,
    // count and actions. Discard in-memory previews promptly even if idle.
    private data class Card(val tag:String?,val id:Int,val notification:Notification)
    private val outstanding=linkedMapOf<String,Card>()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private fun cards(nm:NotificationManager):List<Card>{
        val active=nm.activeNotifications.filter{it.notification.group==group}.map{Card(it.tag,it.id,it.notification)}
        for(card in active){
            val tag=card.tag ?: continue
            val posted=outstanding[tag] ?: continue
            if(card.notification.extras.getString("dispatch")==posted.notification.extras.getString("dispatch"))
                outstanding.remove(tag)
        }
        return active.filter{it.tag==null || it.tag !in outstanding}+outstanding.values
    }
    private fun track(tag:String,card:Notification){
        val entry=Card(tag,2,card)
        outstanding[tag]=entry
        if(outstanding.size>12)outstanding.remove(outstanding.keys.first())
        val dispatch=card.extras.getString("dispatch")
        main.postDelayed({
            synchronized(this){
                if(outstanding[tag]?.notification?.extras?.getString("dispatch")==dispatch)outstanding.remove(tag)
            }
        },900L)
    }
    private fun counts(cards:List<Card>)=cards.filter{it.id==2}
        .groupBy{it.notification.extras.getString("thread")?:it.tag}
        .map{(_,same)->same.maxOf{it.notification.number.coerceAtLeast(1)}}

    // On Android, cancelling a summary also dismisses every child. Compute the
    // intended count from a single snapshot before posting/cancelling anything.
    // Keep an existing summary while one chat remains.
    private fun summarize(ctx:Context,nm:NotificationManager,sizes:List<Int>,hadSummary:Boolean){
        if(sizes.isEmpty()){nm.cancel(summary,3);return}
        if(sizes.size==1 && !hadSummary)return
        val n=sizes.sum()
        val label="$n "+(if(n==1)"message" else "messages")+" from "+sizes.size+
            (if(sizes.size==1)" chat" else " chats")
        val tap=PendingIntent.getActivity(ctx,802,Intent(ctx,Accounts.activity()),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(summary,3,NotificationCompat.Builder(ctx,"messages")
            .setSmallIcon(R.drawable.ic_exwa_chat).setContentTitle(label).setContentText("Account "+Accounts.slot)
            .setContentIntent(tap).setGroup(group).setGroupSummary(true).setOnlyAlertOnce(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN).setAutoCancel(true).build())
    }

    private fun dismiss(ctx:Context,match:(Card)->Boolean){
        val nm=ctx.manager() ?: return
        val snapshot=cards(nm)
        val (remove,keep)=snapshot.partition{it.id==2 && match(it)}
        remove.forEach{it.tag?.let(outstanding::remove);nm.cancel(it.tag,it.id)}
        summarize(ctx,nm,counts(keep),keep.any{it.id==3})
    }
    @Synchronized fun cancel(ctx:Context,chat:String){
        val thread=key(chat)
        dismiss(ctx){chat.isBlank() || it.notification.extras.getString("thread")==thread}
    }
    @Synchronized fun replied(ctx:Context,tag:String?,dispatch:String?){
        if(tag!=null)dismiss(ctx){it.tag==tag && it.notification.extras.getString("dispatch")==dispatch}
    }
    @Synchronized fun revoke(ctx:Context,id:String){
        if(id.isBlank())return
        val tag=Accounts.scoped("msg-"+id)
        dismiss(ctx){it.tag==tag || it.notification.extras.getStringArray("messagesSeen")?.contains(id)==true}
    }
    // Only reuse the portrait already cached by this account. Never wait for
    // a network fetch or expose the avatar when previews are hidden.
    internal fun portrait(ctx:Context,chat:String):Bitmap? = runCatching {
        val key=java.util.UUID.nameUUIDFromBytes(chat.toByteArray())
        val file=ctx.cacheDir.resolve(Accounts.scoped("portraits")).resolve(key.toString()+".jpg")
        if(!file.isFile || file.length() !in 1..524288L ||
            System.currentTimeMillis()-file.lastModified() !in 0..86400000L)return null
        val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false;inSampleSize=1}
        android.graphics.BitmapFactory.decodeFile(file.path,options)
        if(options.outWidth !in 1..8192 || options.outHeight !in 1..8192)return null
        options.inJustDecodeBounds=false
        while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>192)options.inSampleSize*=2
        android.graphics.BitmapFactory.decodeFile(file.path,options)
    }.getOrNull()

    private fun avatar(title:String):Bitmap {
        val bmp=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val canvas=Canvas(bmp)
        paint.color=0xff006b57.toInt()
        canvas.drawCircle(64f,64f,64f,paint)
        paint.color=android.graphics.Color.WHITE
        paint.textSize=56f
        paint.textAlign=Paint.Align.CENTER
        canvas.drawText(app.orubus.exwa.ui.components.avatarInitials(title,1),64f,64f-(paint.descent()+paint.ascent())/2,paint)
        return bmp
    }
    @Synchronized fun show(ctx:Context,id:String,chat:String,title:String,body:String,channel:String,hidden:Boolean,subject:String?=null){
        if(chat.isBlank())return
        val nm=ctx.manager() ?: return
        val thread=key(chat)
        val snapshot=cards(nm)
        val (same,others)=snapshot.partition{it.id==2 && it.notification.extras.getString("thread")==thread}
        val previous=same.maxByOrNull{it.notification.number}
        val old=previous?.notification
        val priorIds=old?.extras?.getStringArray("messagesSeen").orEmpty()
        val replay=id in priorIds
        if(replay && (!hidden || old?.extras?.getBoolean("redacted")==true))return
        val count=(old?.number ?: 0)+(if(replay)0 else 1)
        val ids=priorIds.toList().plus(id).distinct().takeLast(8)
        val groupChat=chat.endsWith("@g.us")
        val conversation=subject?.trim()?.takeIf{it.isNotBlank() && !it.endsWith("@g.us")}?.take(120) ?: "Group"
        // Preserve the original sender and arrival time for each group message.
        // Never rebuild history from a redacted card or guess authors on upgrade.
        val previousStyle=if(hidden || old==null || old.extras.getBoolean("redacted"))null else
            runCatching{NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(old)}.getOrNull()
                ?.takeIf{it.isGroupConversation==groupChat}
        val dispatch=java.util.UUID.randomUUID().toString()
        val extras=Bundle().apply{
            putString("dispatch",dispatch)
            putString("thread",thread);putBoolean("redacted",hidden)
            putStringArray("messagesSeen",ids.toTypedArray())
        }
        val tag=threadTag(chat)
        val fingerprint=owner(ctx).orEmpty()
        fun route(type:String):PendingIntent {
            val receiver=when(Accounts.slot){2->ReplySecond::class.java;3->ReplyThird::class.java;else->ReplyAction::class.java}
            val activity=when(Accounts.slot){2->AlertSecond::class.java;3->AlertThird::class.java;else->AlertPage::class.java}
            val intent=Intent(ctx,if(type=="reply")receiver else activity)
                .setAction(ctx.packageName+"."+type+"."+thread+"."+key(id))
                .putExtra("thread",chat).putExtra("owner",fingerprint).putExtra("type",type).putExtra("tag",tag).putExtra("dispatch",dispatch)
            return if(type=="reply")PendingIntent.getBroadcast(ctx,10,intent,PendingIntent.FLAG_UPDATE_CURRENT or
                if(android.os.Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
            else PendingIntent.getActivity(ctx,11,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val builder=NotificationCompat.Builder(ctx,channel).setSmallIcon(R.drawable.ic_exwa_chat)
            .setColor(0xff00a56a.toInt()).setContentTitle(if(hidden)"exwa" else title).setContentText(if(hidden)"New message" else body.take(500))
            .setSubText("Account "+Accounts.slot).setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(group).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(route("open"))
            .setNumber(count).setOnlyAlertOnce(replay).addExtras(extras)
        if(!hidden){
            val picture=portrait(ctx,chat)
            val person=Person.Builder().setName(title).apply {
                if(!groupChat && picture!=null)setIcon(androidx.core.graphics.drawable.IconCompat.createWithBitmap(picture))
            }.build()
            val style=NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
            if(groupChat)style.setConversationTitle(conversation).setGroupConversation(true)
            previousStyle?.messages?.takeLast(7)?.forEach{prior->
                if(groupChat){
                    if(!prior.person?.name.isNullOrBlank())style.addMessage(prior)
                }else style.addMessage(prior.text,prior.timestamp,person)
            }
            style.addMessage(body.take(500),System.currentTimeMillis(),person)
            builder.setLargeIcon(picture ?: avatar(if(groupChat)conversation else title)).setStyle(style)
            val reply=RemoteInput.Builder("text").setLabel("Reply").build()
            builder.addAction(NotificationCompat.Action.Builder(0,"Reply",route("reply")).addRemoteInput(reply)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setAuthenticationRequired(true).build())
            builder.addAction(NotificationCompat.Action.Builder(0,"Mute",route("mute")).setAuthenticationRequired(true).build())
        }
        val built=builder.build()
        nm.notify(tag,2,built)
        track(tag,built)
        same.filter{it.tag!=tag}.forEach{nm.cancel(it.tag,2)}
        summarize(ctx,nm,counts(others)+count,others.any{it.id==3})
    }
    suspend fun checked(ctx:Context,intent:Intent,reply:Boolean):String? {
        val chat=intent.getStringExtra("thread") ?: return null
        val fingerprint=owner(ctx)?.takeIf{it.isNotBlank()} ?: return null
        if(intent.getStringExtra("owner")!=fingerprint || chat.isBlank() || chat=="status@broadcast")return null
        val prefs=ExwaPrefs(ctx)
        if(!prefs.linked.first())return null
        val opts=prefs.options.first()
        val vault=JSONArray(prefs.vaultChats.first())
        if(opts.concealed(chat) || (0 until vault.length()).any{vault.optString(it)==chat})return null
        if(reply && (prefs.appLock.first() || prefs.hiddenPreviews.first() || opts.on("previews",chat) ||
            opts.silenced(chat) || ctx.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked!=false))return null
        return chat
    }
}

open class ReplyAction:BroadcastReceiver(){
    override fun onReceive(ctx:Context,intent:Intent){
        val text=RemoteInput.getResultsFromIntent(intent)?.getCharSequence("text")?.toString()?.trim()?.takeIf{it.isNotEmpty()} ?: return
        val token=goAsync()
        CoroutineScope(Dispatchers.IO).launch{
            try{
                val chat=MessageAlerts.checked(ctx,intent,true) ?: error("Unlock to reply")
                require(text.length<=4096)
                Outbox.enqueue(ctx,"messages.send",JSONObject().put("to",chat).put("text",text),intent.getStringExtra("owner"))
                MessageAlerts.replied(ctx,intent.getStringExtra("tag"),intent.getStringExtra("dispatch"))
            }catch(_:Exception){
                withContext(Dispatchers.Main){android.widget.Toast.makeText(ctx,"Reply not queued. Open EXWA to reply.",android.widget.Toast.LENGTH_LONG).show()}
            }finally{token.finish()}
        }
    }
}
class ReplySecond:ReplyAction()
class ReplyThird:ReplyAction()

open class AlertPage:ComponentActivity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        lifecycleScope.launch{
            val chat=withContext(Dispatchers.IO){runCatching{MessageAlerts.checked(this@AlertPage,intent,false)}.getOrNull()}
            if(intent.getStringExtra("type")=="mute"){
                if(chat==null || ExwaPrefs(this@AlertPage).appLock.first()){finish();return@launch}
                setContent{androidx.compose.material3.MaterialTheme(colorScheme=if(androidx.compose.foundation.isSystemInDarkTheme())
                    androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()){
                    MuteDuration(ExwaPrefs(this@AlertPage),chat){finish()}
                }}
            }else{
                MessageAlerts.pendingChat.value=chat
                if(chat!=null)MessageAlerts.cancel(this@AlertPage,chat)
                startActivity(Intent(this@AlertPage,Accounts.activity()).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        }
    }
}
class AlertSecond:AlertPage()
class AlertThird:AlertPage()
