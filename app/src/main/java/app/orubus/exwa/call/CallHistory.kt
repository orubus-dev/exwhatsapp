package app.orubus.exwa.call

import app.orubus.exwa.data.Message
import org.json.JSONObject

// History contains setup messages, not media statistics. Do not infer a
// connected duration from the interval between an offer and an end signal.
internal data class CallRecord(
    val message:String,val chat:String,val canonical:String,val mine:Boolean,val timestamp:Long,
    val kind:String,val call:String,val video:Boolean
)

internal fun callHistory(log:List<CallRecord>,now:Long):List<Message> =
    log.groupBy { Triple(it.canonical,it.call,it.video) }.values.mapNotNull { entries ->
        val offer=entries.filter { it.kind=="offer" }.minByOrNull{it.timestamp} ?: return@mapNotNull null
        val related=entries.filter { it.timestamp-offer.timestamp in -15000L..75000L }
        val result=when {
            related.any{(it.kind=="answer" || it.kind=="accept") && it.mine!=offer.mine}->"answered"
            related.any{it.kind=="decline" && it.mine!=offer.mine}->"declined"
            related.any{it.kind=="end"} || now-offer.timestamp>=75000L->if(offer.mine)"unanswered" else "missed"
            else->"ringing"
        }
        Message(offer.message,offer.chat,offer.mine,offer.timestamp,if(offer.video)"exwa video" else "exwa voice",
            "call",meta=JSONObject().put("callResult",result).toString())
    }.sortedByDescending { it.ts }
