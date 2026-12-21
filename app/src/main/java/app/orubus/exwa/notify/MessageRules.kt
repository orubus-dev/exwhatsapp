package app.orubus.exwa.notify

import android.app.NotificationManager
import android.content.Context
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.features.WorkflowPolicy
import kotlinx.coroutines.flow.first

internal suspend fun runMessageRules(ctx:Context,prefs:ExwaPrefs,chat:String,body:String,kind:String) {
    val ledger=prefs.automation.first()?:return
    val minute=WorkflowPolicy.now()
    val matched=ledger.rules.filter{WorkflowPolicy.matches(it,chat,body,kind,minute)}
    val label=WorkflowPolicy.label(matched)
    val options=prefs.options.first()
    if(options.quiet(chat) || options.on("previews",chat))return
    if(matched.isEmpty() && label==options.get("matchedCategory",chat))return
    val manager=ctx.getSystemService(NotificationManager::class.java)
    val notify=matched.filter{"notify" in it.steps}
    val allowed=manager!=null && manager.areNotificationsEnabled() &&
        (manager.getNotificationChannel(NotificationEngine.CH_SYSTEM)?.importance?:0)>NotificationManager.IMPORTANCE_NONE
    // One notification per matched event, even if many rules ask for one.
    prefs.updateAutomation(ledger.owner,chat to label){snapshot->
        check(snapshot.rules==ledger.rules)
        matched.fold(snapshot){log,rule->
            val ok="notify" !in rule.steps || allowed
            val detail=if(ok)rule.steps.joinToString(" · ") else "Notification blocked by Android"
            log.logged(rule.name,ok,detail)
        }
    }
    if(notify.isNotEmpty() && allowed){
        NotificationEngine.post(ctx,"wf-"+notify.first().id,
            if(notify.size==1)notify.first().name else "Matched "+notify.size+" rules",
            "A new message matched your rules",NotificationEngine.CH_SYSTEM)
    }
}
