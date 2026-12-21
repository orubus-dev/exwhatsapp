package app.orubus.exwa.features

import android.content.Context
import android.util.Base64
import androidx.security.crypto.MasterKey
import app.orubus.exwa.Accounts
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** Stored as a single protected record in the account's multiprocess DataStore.
 * A stale editor may merge a fresh run log but may never undo another editor's revocation. */
internal data class WorkflowLedger(
    val owner:String,
    val rules:List<FeatureStore.Workflow> = emptyList(),
    val runs:List<FeatureStore.RunLog> = emptyList()
){
    fun recentRuns(now:Long)=runs.count{it.atMs>now-86_400_000L && it.atMs<=now}

    fun reviewed(before:List<FeatureStore.Workflow>,after:List<FeatureStore.Workflow>):WorkflowLedger{
        check(before==rules)
        require(after.size<=48 && after.distinctBy{it.id}.size==after.size && after.all(WorkflowPolicy::valid))
        return copy(rules=after)
    }

    fun logged(name:String,ok:Boolean,detail:String,at:Long=System.currentTimeMillis()):WorkflowLedger{
        val event=FeatureStore.RunLog(java.util.UUID.randomUUID().toString(),name.take(100),at,ok,detail.take(140))
        return copy(runs=(listOf(event)+runs).take(200))
    }

    fun encode():String{
        val entries=JSONArray()
        rules.forEach{w->
            entries.put(JSONObject().put("id",w.id).put("name",w.name).put("trigger",w.trigger)
                .put("condition",w.condition).put("actions",JSONArray(w.steps)).put("enabled",w.enabled))
        }
        val events=JSONArray()
        runs.forEach{r->events.put(JSONObject().put("id",r.id).put("name",r.workflow)
            .put("ok",r.ok).put("at",r.atMs).put("detail",r.detail))}
        return JSONObject().put("owner",owner).put("rules",entries).put("runs",events).toString()
    }

    companion object {
        fun decode(owner:String,raw:String):WorkflowLedger{
            val data=JSONObject(raw)
            require(owner.isNotBlank() && data.getString("owner")==owner)
            val entries=data.getJSONArray("rules")
            val events=data.getJSONArray("runs")
            require(entries.length()<=48 && events.length()<=200)
            val rules=List(entries.length()){i->
                val w=entries.getJSONObject(i)
                val a=w.getJSONArray("actions")
                require(a.length() in 1..3)
                FeatureStore.Workflow(w.getString("id"),w.getString("name"),w.getString("trigger"),
                    w.getString("condition"),a.getString(0),"",w.getBoolean("enabled"),
                    (1 until a.length()).map{a.getString(it)})
            }
            return WorkflowLedger(owner).reviewed(emptyList(),rules).copy(runs=List(events.length()){i->
                val r=events.getJSONObject(i)
                FeatureStore.RunLog(r.getString("id"),r.getString("name"),r.getLong("at"),r.getBoolean("ok"),r.getString("detail"))
            })
        }
    }
}

/** Rules contain user keywords and contact IDs. Keep them encrypted at rest when crossing processes. */
internal class WorkflowVault(private val ctx:Context) {
    private val alias=Accounts.scoped("exwa_automation_v1")
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        if(!store.containsAlias(alias))MasterKey.Builder(ctx.applicationContext,alias)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return requireNotNull(store.getKey(alias,null) as? SecretKey)
    }
    fun read(owner:String,stored:String?):WorkflowLedger {
        if(stored==null)return WorkflowLedger(owner)
        val bytes=Base64.decode(stored,Base64.NO_WRAP)
        require(bytes.size>=28)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes,0,12))
        cipher.updateAAD(owner.toByteArray())
        return WorkflowLedger.decode(owner,String(cipher.doFinal(bytes,12,bytes.size-12),Charsets.UTF_8))
    }
    fun write(state:WorkflowLedger):String{
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        cipher.updateAAD(state.owner.toByteArray())
        check(cipher.iv.size==12)
        return Base64.encodeToString(cipher.iv+cipher.doFinal(state.encode().toByteArray()),Base64.NO_WRAP)
    }
}
