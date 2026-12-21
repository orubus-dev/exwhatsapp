package app.orubus.exwa.notify

import app.orubus.exwa.data.*
import app.orubus.exwa.ui.screens.GuestChat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** No implicit audiences, no backlog replies and no retries on ambiguous sends. */
internal object BusinessRules {
    data class Rule(val word:String,val answer:String,val ai:Boolean,val review:Boolean)
    fun match(options:ExwaPrefs.Options,chat:String,body:String,age:Long):Rule? {
        if(!options.on("business",default=true) || options.quiet(chat) || options.silenced(chat) ||
            options.on("previews",chat) || !options.on("respond",chat) ||
            age !in -5000L..60000L || body.length !in 1..800 ||
            !chat.matches(Regex("""[0-9-]{1,32}@(s\.whatsapp\.net|lid|g\.us)"""))) return null
        val word=options.get("keyword",chat).trim()
        val answer=options.get("response",chat).trim()
        val ai=options.on("autoAi",chat)
        if(word.length !in 2..64 || answer.length !in 1..500 || !body.trim().equals(word,true) ||
            answer.startsWith(app.orubus.exwa.call.CallWire.PREFIX) || answer.contains('\u0000') ||
            answer.equals(word,true) || body.any{it.isDigit()} && ai) return null
        return Rule(word,answer,ai,options.on("reviewReplies",chat))
    }
    fun safeRewrite(answer:String,rule:Rule):Boolean =
        answer.length in 1..500 && answer.none(Char::isISOControl) && !answer.equals(rule.word,true) &&
            !answer.startsWith(app.orubus.exwa.call.CallWire.PREFIX) &&
            !android.util.Patterns.WEB_URL.matcher(answer).find() && !android.util.Patterns.EMAIL_ADDRESS.matcher(answer).find() &&
            answer.filter(Char::isDigit)==rule.answer.filter(Char::isDigit)

    suspend fun respond(prefs:ExwaPrefs,chat:String,body:String,time:Long,id:String) {
        val rule=match(prefs.options.first(),chat,body,System.currentTimeMillis()-time) ?: return
        val permit=prefs.replyPermit(rule.ai)?:return
        fun eligible(options:ExwaPrefs.Options)=CoreBus.connected &&
            match(options,chat,body,System.currentTimeMillis()-time)==rule
        if(!prefs.reserveReply(permit,chat,id,::eligible))return
        suspend fun authorized():Boolean{
            val opts=prefs.options.first()
            val hidden=opts.privateAuthors(prefs.vaultChats.first()){prefs.localMatches.first()+prefs.phoneAliases.first()}
                ?:return false
            return eligible(opts) && chat !in hidden && opts.get("lastInbound",chat)==id && prefs.replyPermit(rule.ai)==permit
        }
        if(!authorized())return
        val answer=if(rule.ai) {
            prefs.replyEvent(permit,chat,id,"Requested template rewrite",show=false)
            val client=GuestChat()
            try {
                if(!authorized())return
                val proposed=client.send("Rewrite this approved business reply in one short sentence. Preserve facts, never add links or promises. Return the reply only.\n"+rule.answer).trim()
                if(!safeRewrite(proposed,rule)){
                    prefs.replyEvent(permit,chat,id,"Rewrite rejected · nothing sent")
                    return
                }
                proposed
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                prefs.replyEvent(permit,chat,id,"Rewrite unavailable · nothing sent")
                return
            }finally{client.close()}
        } else rule.answer
        if(!authorized())return
        if(rule.review || permit.reviewOnly){
            if(prefs.offerReview(chat,id,answer,permit))prefs.replyEvent(permit,chat,id,"Review in chat · nothing sent")
            return
        }
        val sent=try{
            val result=CoreBus.request("messages.send",JSONObject().put("to",chat).put("text",answer))
            result.optBoolean("ok") && !result.optJSONObject("result")?.optString("id").isNullOrBlank()
        }catch(e:CancellationException){throw e}
        catch(_:Exception){false}
        prefs.replyEvent(permit,chat,id,if(sent)"Reply acknowledged" else "Reply unconfirmed · check chat")
    }
}
