package app.orubus.exwa.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.orubus.exwa.Accounts
import app.orubus.exwa.ui.screens.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject

internal fun statusOwner(phone:String)=phone.substringBefore('@').substringBefore(':').substringBefore('.').filter{it in '0'..'9'}

// The payload is immutable. Retrying a missing file or a rejected audience
// cannot change the bytes or the recipients that would be submitted.
internal fun retryableStatus(state:String,error:String)=state=="unconfirmed" ||
    (state=="failed" && error !in setOf("Expired","Source unavailable","Privacy changed",
        "File changed","Invalid file","Missing file","File unavailable","Check file size",
        "Unsupported file","Unsupported media","Caption too long","Check audience","No recipients","Confirm audience"))

// Independent of chat delivery. A single worker in each account's engine drains
// local files in Send order. Only the worker may own an in-flight row.
internal class StatusQueue(private val ctx:Context,dbName:String=Accounts.scoped("status_delivery.db")):
    SQLiteOpenHelper(ctx,dbName,null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE posts(id INTEGER PRIMARY KEY AUTOINCREMENT,owner TEXT NOT NULL,
            payload TEXT NOT NULL,state TEXT NOT NULL,created INTEGER NOT NULL,error TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX by_owner ON posts(owner,state,id)")
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=Unit
    data class Item(val id:Long,val owner:String,val payload:String,val state:String,val created:Long,val error:String)
    fun enqueue(owner:String,p:JSONObject):Long{
        require(owner.length in 7..15 && owner.all{it in '0'..'9'})
        require(p.getJSONArray("audience").length()>0)
        return writableDatabase.insertOrThrow("posts",null,ContentValues().apply{
            put("owner",owner);put("payload",p.toString());put("created",System.currentTimeMillis())
            put("state","queued");put("error","")
        }).also{QueueSignal.STATUS.notifyReady(ctx)}
    }
    fun list(owner:String,nextOnly:Boolean=false):List<Item>{
        val filter=if(nextOnly)" AND state='queued' ORDER BY id LIMIT 1" else " ORDER BY id"
        return readableDatabase.rawQuery("SELECT id,owner,payload,state,created,error FROM posts WHERE owner=?"+filter,arrayOf(owner)).use{c->
            buildList{while(c.moveToNext())add(Item(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getString(5)))}
        }
    }
    // Poll only delivery metadata. A payload can include thousands of contacts.
    data class Row(val id:Long,val owner:String,val state:String,val error:String)
    fun overview(owner:String):List<Row> = readableDatabase.rawQuery(
        "SELECT id,state,error FROM posts WHERE owner=? ORDER BY id",arrayOf(owner)
    ).use{c->buildList{while(c.moveToNext())add(Row(c.getLong(0),owner,c.getString(1),c.getString(2)))}}
    fun lookup(row:Row):Item? = readableDatabase.rawQuery(
        "SELECT payload,created FROM posts WHERE "+where,
        arrayOf(row.id.toString(),row.owner,row.state,row.error)
    ).use{c->if(c.moveToFirst())Item(row.id,row.owner,c.getString(0),row.state,c.getLong(1),row.error) else null}
    private fun match(item:Item)=arrayOf(item.id.toString(),item.owner,item.state,item.error)
    private val where="id=? AND owner=? AND state=? AND error=?"
    private fun change(item:Item,state:String,error:String="")=writableDatabase.update("posts",ContentValues().apply{
        put("state",state);put("error",error.take(96))
    },where,match(item))==1
    fun retry(item:Item):Boolean{
        if(!retryableStatus(item.state,item.error) || !change(item,"queued"))return false
        QueueSignal.STATUS.notifyReady(ctx)
        return true
    }
    fun cancel(item:Item)=item.state!="sending" && remove(item)
    private fun remove(item:Item):Boolean{
        if(writableDatabase.delete("posts",where,match(item))!=1)return false
        runCatching{Outbox.file(ctx,JSONObject(item.payload))?.delete()}
        return true
    }
    fun clear(){writableDatabase.delete("posts",null,null)}
    fun recover(){writableDatabase.execSQL("UPDATE posts SET state='unconfirmed',error='Send unconfirmed' WHERE state='sending'")}
    suspend fun dispatch(item:Item,review:suspend (JSONObject)->String?,send:suspend (JSONObject)->JSONObject){
        if(item.state!="queued" || !change(item,"sending"))return
        val sending=item.copy(state="sending")
        var submitted=false
        try{
            val p=JSONObject(item.payload)
            val problem=if(System.currentTimeMillis()-item.created !in 0L until 86400000L)"Expired" else review(p)
            if(problem!=null){change(sending,"failed",problem);return}
            val audience=if(p.optBoolean("_closeFriends"))"friends" else StatusPrivacy.parse(p.optString("_privacy")).mode
            p.remove("_closeFriends")
            p.remove("_privacy");p.remove("_source")
            submitted=true
            val reply=send(p)
            val ack=reply.optJSONObject("result")
            if(reply.optBoolean("ok") && ack!=null && ack.optString("id").isNotBlank()){
                // A successful post is never resubmitted, even if poster decoding fails.
                val m=Message(ack.getString("id"),"status@broadcast",true,ack.optLong("ts"),"","status")
                runCatching{app.orubus.exwa.ui.screens.StoryProgress(ctx).audience(m,audience)}
                val file=Outbox.file(ctx,p)
                if(file!=null)runCatching{
                    StoryArtwork.save(m,file,p.optString("kind"))?.let{StoryArtwork.publish(ctx,m,it)}
                }
                remove(sending)
                val skipped=ack.optInt("skipped")
                if(skipped>0)withContext(Dispatchers.Main){ctx.notice(statusConfirmation(skipped))}
                return
            }
            val reason=reply.optString("error")
            when{
                reason=="Offline"->change(sending,"queued")
                reason in setOf("File changed","Invalid file","Missing file","File unavailable","Check file size") ||
                    statusFailure(reason)!=statusFailure("Send unconfirmed")->change(sending,"failed",reason)
                else->change(sending,"unconfirmed","Send unconfirmed")
            }
        }catch(e:Exception){
            change(sending,if(submitted)"unconfirmed" else "failed",if(submitted)"Send unconfirmed" else "Review failed")
            if(e is CancellationException)throw e
        }
    }
    suspend fun runEngine()=withContext(Dispatchers.IO){
        recover()
        val prefs=ExwaPrefs(ctx)
        QueueSignal.STATUS.listen(ctx){wake->
            while(currentCoroutineContext().isActive){
                var wait=2000L
                try{
                    val any=readableDatabase.rawQuery("SELECT 1 FROM posts WHERE state='queued' LIMIT 1",null).use{it.moveToFirst()}
                    if(any){
                        val link=CoreBus.request("pair.status").getJSONObject("result")
                        val owner=statusOwner(link.optString("phone"))
                        if(link.optBoolean("registered") && link.optBoolean("connected") && !link.optBoolean("needsRepair") &&
                            owner==statusOwner(prefs.phone.first()) && prefs.linked.first()){
                            val next=list(owner,true).firstOrNull()
                            if(next!=null){
                                dispatch(next,{p->
                                    val current=prefs.statusDirectory(ctx,p.optBoolean("_closeFriends"))
                                    val source=p.optString("_source")
                                    val list=p.getJSONArray("audience")
                                    val targets=current.targets.toHashSet()
                                    when{
                                        current.privacy!=StatusPrivacy.parse(p.getString("_privacy")) ||
                                            (0 until list.length()).any{list.getString(it) !in targets}->"Privacy changed"
                                        source.isNotBlank() && HistoryReader(ctx).statusFeed(System.currentTimeMillis())
                                            .firstOrNull{it.storyKey()==source}?.let{allowedReshare(ctx,prefs,it)}!=true->"Source unavailable"
                                        else->null
                                    }
                                }){post->CoreBus.request("status.post",post)}
                                // Drain independent posts immediately, but avoid a busy loop if
                                // pair.status was stale and dispatch returned the same row offline.
                                wait=if(list(owner,true).firstOrNull()?.id==next.id)2000L else 0L
                            }
                        }else wait=2000L
                    }
                }catch(_:Exception){currentCoroutineContext().ensureActive();wait=2000L}
                if(wait>0L)withTimeoutOrNull(wait){wake.receive()}
            }
        }
    }
}
