package app.orubus.exwa.data

import android.content.Context
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

data class StatusContact(val id:String,val name:String,val saved:Boolean)

data class StatusPrivacy(val mode:String="contacts",val ids:Set<String> = emptySet()){
    val label get()=when(mode){
        "friends" -> "Close friends"
        "contacts" -> "My contacts"
        "except" -> "My contacts except…"
        "only" -> "Only share with…"
        else -> "Check privacy"
    }
    fun targets(people:List<StatusContact>)=people.filter {
        when(mode){
            "contacts" -> it.saved
            "except" -> it.saved && it.id !in ids
            "only" -> it.id in ids
            else -> false
        }
    }.map{it.id}.distinct()
    fun encode()=JSONObject().put("mode",mode).put("ids",JSONArray(ids.toList())).toString()
    companion object {
        fun parse(raw:String):StatusPrivacy {
            if(raw.isEmpty())return StatusPrivacy()
            return runCatching {
                val json=JSONObject(raw)
                val entries=json.getJSONArray("ids")
                val ids=(0 until entries.length()).mapTo(hashSetOf()){entries.getString(it)}
                require(ids.all{HistoryReader.number(it)!=null && HistoryReader.base(it)==it && it.endsWith("@s.whatsapp.net")})
                StatusPrivacy(json.getString("mode"),ids)
            }.getOrElse{StatusPrivacy("invalid")}
        }
    }
}

internal data class StatusDirectory(val privacy:StatusPrivacy,val people:List<StatusContact>){
    val targets=privacy.targets(people)
}

internal suspend fun ExwaPrefs.statusDirectory(context:Context,friends:Boolean=false):StatusDirectory {
    val opts=options.first()
    val privacy=if(friends)StatusPrivacy.parse(opts.get("statusCloseFriends")).takeIf{it.mode=="only"}?:StatusPrivacy("only")
        else StatusPrivacy.parse(opts.get("statusAudience"))
    return StatusDirectory(privacy,
        HistoryReader(context).statusContacts(opts,vaultChats.first(),phone.first()))
}
