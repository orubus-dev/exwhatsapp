package app.orubus.exwa

import app.orubus.exwa.data.Message
import app.orubus.exwa.ui.screens.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

internal fun checkForwarding(){
    val meta=JSONObject().put("fileName","Report.pdf").put("mimetype","application/pdf")
        .put("mediaKey","private").put("directPath","/private").put("localPath","/local")
    val item=Message("doc","123@g.us",false,1,"Report.pdf","document",meta=meta.toString())
    val plain=forwardPayload(item)
    check(plain.getString("text").isEmpty() && plain.getString("name")=="Report.pdf")
    check(!plain.has("mediaKey") && !plain.has("directPath") && !plain.has("localPath"))
    val doc=item.copy(body="Read this",meta=meta.put("caption","Read this").toString())
    val payload=forwardPayload(doc)
    check(payload.getString("text")=="Read this" && payload.getString("name")=="Report.pdf")
    check(forwardSummary(doc)=="Report.pdf · Read this")
    check(forwardPayload(item.copy(kind="ptt",meta="")).getString("kind")=="voice")
    check(forwardPayload(item.copy(kind="image",body="A dog",meta="")).getString("text")=="A dog")
    check(runCatching{forwardPayload(doc.copy(viewOnce=true))}.isFailure)
    check(runCatching{forwardPayload(doc.copy(deleted=true))}.isFailure)
    val group=ForwardTarget("123@g.us","Design")
    val contact=ForwardTarget("123@lid","Designer")
    val recipients=listOf(contact,group)
    check(filterForwardTargets(recipients,"design","Groups",emptyList())==listOf(group))
    check(filterForwardTargets(recipients,"","Contacts",emptyList())==listOf(contact))
    check(filterForwardTargets(recipients,"","Recent",listOf(group.id))==listOf(group))
    runBlocking {
        val jobs=forwardJobs(2,listOf(contact.id,group.id,contact.id))
        val queued=mutableSetOf<ForwardJob>()
        val failed=failedForwards(jobs){if(it==jobs[1])error("Storage") else check(queued.add(it))}
        check(queued.size==3 && failed==listOf(jobs[1]))
        check(failedForwards(failed){check(queued.add(it))}.isEmpty() && queued.size==4)
    }
    val participants=groupMentionNames(mapOf("123:1@lid" to "+12025550115  ~Push","124@lid" to "Hidden"),
        mapOf("12025550115@s.whatsapp.net" to "Saved name"),mapOf("123@lid" to "12025550115@s.whatsapp.net"),
        setOf("124@lid")){false}
    check(participants==mapOf("123@lid" to "Saved name"))
    val mention=item.copy(kind="text",body="Hi @123:1@lid and @124",meta="""{"mentions":["123:1@lid","124@lid"]}""")
    check(mentionText(mention,participants){}.text=="Hi @Saved name and @Participant")
    check(mentionQuery("(@alex")=="alex")
}
