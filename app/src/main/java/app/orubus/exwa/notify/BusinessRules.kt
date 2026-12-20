package app.orubus.exwa.notify

import app.orubus.exwa.data.*
import app.orubus.exwa.ui.screens.GuestChat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** No implicit audiences, no backlog replies and no retries on ambiguous sends. */
internal object BusinessRules {
    private val gate=Mutex()
    data class Rule(val word:String,val answer:String,val ai:Boolean,val review:Boolean)
    fun match(options:ExwaPrefs.Options,chat:String,body:String,age:Long):Rule? {
        if(!options.on("business",default=true) || options.quiet(chat) || !options.on("respond",chat) ||
            age !in -5000L..60000L || body.length !in 1..800 ||
            !chat.matches(Regex("""[0-9-]{1,32}@(s\.whatsapp\.net|lid|g\.us)"""))) return null
        val word=options.get("keyword",chat).trim()
        val answer=options.get("response",chat).trim()
        val ai=options.on("autoAi",chat)
        if(word.length !in 2..64 || answer.length !in 1..500 || !body.trim().equals(word,true) ||
            answer.equals(word,true) || body.any{it.isDigit()} && ai) return null
        return Rule(word,answer,ai,options.on("reviewReplies",chat))
    }
    suspend fun respond(prefs:ExwaPrefs,chat:String,body:String,time:Long,id:String) {
        val rule=match(prefs.options.first(),chat,body,System.currentTimeMillis()-time) ?: return
        if(rule.ai && (!prefs.aiEnabled.first() || !prefs.aiReplies.first()))return
        val reservations=gate.withLock {
            val now=System.currentTimeMillis()
            val latest=prefs.options.first()
            val last=latest.get("lastReply",chat).toLongOrNull() ?: 0
            if(now-last<600000L || latest.get("lastInbound",chat)==id || !CoreBus.connected) return
            prefs.option("lastInbound",id,chat)
            prefs.option("lastReply",now,chat)
            prefs.options.first().get("lastInbound",chat)==id
        }
        if(!reservations) return
        val answer=if(rule.ai) {
            if(!prefs.aiEnabled.first() || !prefs.aiReplies.first()) return
            prefs.auditReply("Requested template rewrite")
            val client=GuestChat()
            try {
                client.send("Rewrite this approved business reply in one short sentence. Preserve facts, never add links or promises. Return the reply only.\n"+rule.answer)
                    .trim().takeIf { it.length in 1..500 && !it.contains("://") && !it.equals(rule.word,true) } ?: return
            } finally {client.close()}
        } else rule.answer
        val opts=prefs.options.first()
        if(match(opts,chat,body,System.currentTimeMillis()-time)!=rule || opts.get("lastInbound",chat)!=id ||
            (rule.ai && (!prefs.aiEnabled.first() || !prefs.aiReplies.first())) || !CoreBus.connected) return
        if(rule.review){
            if(prefs.offerReview(chat,id,answer,rule.ai)){
                if(rule.ai)prefs.auditReply("Reply waiting for review")
                prefs.option("replyResult","Review in chat · nothing sent",chat)
            }
            return
        }
        val sent=CoreBus.request("messages.send",JSONObject().put("to",chat).put("text",answer)).optBoolean("ok")
        if(rule.ai)prefs.auditReply(if(sent)"AI reply acknowledged" else "AI reply unconfirmed")
        prefs.option("replyResult",if(sent)"Last reply acknowledged" else "Last reply unconfirmed",chat)
    }
}
