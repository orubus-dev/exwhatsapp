package app.orubus.exwa.features

import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/** Declarative rules have no reference to a Context or access to network, message history or files. */
internal object WorkflowPolicy {
    val triggers=listOf("message","keyword","contact","schedule","media")
    val actions=listOf("log","notify","priority","document","follow-up")
    private val media=setOf("image","video","audio","ptt","document","sticker")
    private fun minute(text:String):Int? {
        if(!text.matches(Regex("""\d{1,2}(:\d{2})?""")))return null
        val h=text.substringBefore(':').toInt()
        val m=text.substringAfter(':',"00").toInt()
        return if(h in 0..23 && m in 0..59)h*60+m else null
    }
    fun window(s:String):Pair<Int,Int>?{
        val split=s.split("-")
        if(split.size!=2)return null
        val from=minute(split[0].trim())?:return null
        val to=minute(split[1].trim())?:return null
        return if(from==to)null else from to to
    }
    fun valid(w:FeatureStore.Workflow):Boolean {
        if(w.id.isBlank() || w.id.length>64 || w.actionArg.isNotEmpty() ||
            w.steps.size !in 1..3 || w.steps.distinct().size!=w.steps.size ||
            w.steps.any{it !in actions} || w.steps.count{classification(it)!=null}>1)return false
        if(w.name.isBlank() || w.name.length>60 || w.name.any{it.isISOControl()} ||
            w.condition.length>96 || w.condition.any{it.isISOControl()} || w.action !in actions)return false
        return when(w.trigger){
            "keyword"->w.condition.isNotBlank()
            "message"->w.condition.isEmpty()
            "schedule"->window(w.condition)!=null
            "media"->w.condition in media
            "contact"->w.condition.matches(Regex("""\+?[0-9]{6,18}(@(lid|s\.whatsapp\.net|g\.us))?"""))
            else->false
        }
    }
    fun matches(w:FeatureStore.Workflow,chat:String,text:String,kind:String,now:Int):Boolean{
        if(!w.enabled || !valid(w))return false
        return when(w.trigger){
            "keyword"->text.take(8192).contains(w.condition,true)
            "contact"->if('@' in w.condition)chat==w.condition else chat==w.condition.removePrefix("+")+"@s.whatsapp.net"
            "media"->kind==w.condition
            "schedule"->{
                val (from,to)=window(w.condition)?:return false
                if(from<to)now in from until to else now>=from || now<to
            }
            else->true
        }
    }
    fun toggle(w:FeatureStore.Workflow,step:String):FeatureStore.Workflow {
        require(step in actions)
        val current=w.steps.filter{it in actions}
        if(step in current)return w.withSteps(current-step)
        return w.withSteps(current.filterNot{classification(it)!=null && classification(step)!=null}+step)
    }
    fun label(rules:List<FeatureStore.Workflow>):String {
        val steps=rules.flatMap{it.steps}
        return listOf("priority","follow-up","document").firstNotNullOfOrNull{if(it in steps)classification(it) else null}.orEmpty()
    }
    fun now():Int=Calendar.getInstance().run{get(Calendar.HOUR_OF_DAY)*60+get(Calendar.MINUTE)}
    fun draft(text:String):FeatureStore.Workflow{
        require(text.length<=900)
        val data=JSONObject(text.trim().removePrefix("\u0060\u0060\u0060json").removeSuffix("\u0060\u0060\u0060"))
        val key=if(data.has("actions"))"actions" else "action"
        require(data.keys().asSequence().toSet()==setOf("name","trigger","condition",key))
        val steps=if(key=="action")listOf(data.get(key) as String) else {
            val choices=data.getJSONArray(key)
            require(choices.length() in 1..3)
            List(choices.length()){choices.get(it) as String}
        }
        val w=FeatureStore.Workflow(UUID.randomUUID().toString(),data.get("name") as String,
            data.get("trigger") as String,data.get("condition") as String,steps.first(),"",false,steps.drop(1))
        require(w.trigger!="contact" && valid(w))
        return w
    }
    fun classification(action:String):String?=when(action){
        "priority"->"Priority"
        "document"->"Documents"
        "follow-up"->"Follow up"
        else->null
    }
}
