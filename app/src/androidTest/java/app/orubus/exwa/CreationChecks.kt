package app.orubus.exwa

import app.orubus.exwa.ui.screens.Space
import app.orubus.exwa.ui.screens.createdSpaceId
import app.orubus.exwa.ui.screens.spaceParticipant
import org.json.JSONObject

/** Offline fixture only. Never creates a group or notifies a contact. */
internal fun verifySpaceCreation(){
    val owner="15550101010"
    check(spaceParticipant("123@lid","",owner))
    check(spaceParticipant("15550101011@s.whatsapp.net","+1 555 010 1011",owner))
    check(!spaceParticipant("123@lid","+1 555 010 1010",owner))
    check(!spaceParticipant("15550101010@s.whatsapp.net","",owner))
    for(id in listOf("123@g.us","123@newsletter","12:4@lid","123@lid@lid","@lid","0@s.whatsapp.net","status@broadcast")){
        check(!spaceParticipant(id,"",owner))
    }
    fun result(kind:String,jid:String)=JSONObject().put("ok",true).put("result",JSONObject().put("kind",kind).put("jid",jid))
    for(type in Space.values()){
        val id=if(type==Space.CHANNEL)"111@newsletter" else "111@g.us"
        check(createdSpaceId(type,result(type.label,id))==id)
        check(createdSpaceId(type,result(type.label,id).put("ok",false))==null)
        check(createdSpaceId(type,result("unknown",id))==null)
        check(createdSpaceId(type,result(type.label,"bad"+id))==null)
        check(createdSpaceId(type,JSONObject().put("ok",true))==null)
    }
    check(createdSpaceId(Space.CHANNEL,result("channel","111@g.us"))==null)
    check(createdSpaceId(Space.GROUP,result("group","111@newsletter"))==null)
}
