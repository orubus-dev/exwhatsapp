package app.orubus.exwa.ui.screens

import android.content.Context
import app.orubus.exwa.Accounts
import app.orubus.exwa.data.Message

// Local navigation is independent of network read receipts. Keys contain no names,
// captions, phone numbers or content, and are scoped to the active account.
internal class StoryProgress(context:Context){
    private val prefs=context.applicationContext.getSharedPreferences(Accounts.scoped("status-progress-v1"),Context.MODE_PRIVATE)
    private fun key(m:Message):String{
        val bytes=java.security.MessageDigest.getInstance("SHA-256").digest(m.storyKey().toByteArray())
        return m.ts.toString()+"."+android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)
    }
    fun audience(m:Message):String?=prefs.getString(key(m)+".audience",null)
    fun audience(m:Message,mode:String){
        if(m.fromMe && m.ts>0 && mode in setOf("contacts","except","only","friends"))
            prefs.edit().putString(key(m)+".audience",mode).apply()
    }
    fun viewed(m:Message){prefs.edit().putBoolean(key(m),true).apply()}
    fun position(m:Message)=prefs.getLong(key(m)+".position",0L)
    fun save(m:Message,position:Long,duration:Long){
        if(m.deleted || m.viewOnce || duration<=0)return
        val k=key(m)+".position"
        val bookmark=resumePosition(position,duration)
        if(bookmark==0L)prefs.edit().remove(k).apply() else prefs.edit().putLong(k,bookmark).apply()
    }
    fun restore(posts:List<Message>,now:Long):Set<String>{
        val all=prefs.all
        val edit=prefs.edit()
        all.keys.forEach{k->
            val stamp=k.substringBefore('.').toLongOrNull()?:0L
            if(stamp<=now-86400000L)edit.remove(k)
        }
        edit.apply()
        return posts.filter{!it.deleted && !it.viewOnce && now-it.ts in 0L until 86400000L && all[key(it)]==true}
            .mapTo(hashSetOf()){it.storyKey()}
    }
}

internal fun resumePosition(position:Long,duration:Long)=
    if(position>0L && duration-position>250L)position else 0L

internal fun statusGroups(visible:List<List<Message>>,seen:Map<String,Boolean>)=
    visible.filter{it.isNotEmpty() && !it.first().fromMe}.partition{batch->batch.any{seen[it.storyKey()]!=true}}

// A fresh visit to My status starts at the oldest active post. Returning to
// an open player is handled by its own saved key and playback position.
internal fun storyStart(batch:List<Message>,seen:Map<String,Boolean>,position:(Message)->Long):Message {
    if(batch.first().fromMe)return batch.minBy{it.ts}
    return batch.lastOrNull{position(it)>0L}?:batch.firstOrNull{seen[it.storyKey()]!=true}?:batch.first()
}
