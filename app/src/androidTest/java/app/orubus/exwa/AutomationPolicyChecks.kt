package app.orubus.exwa

import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.features.LocalJob
import app.orubus.exwa.features.AutomationBackup
import app.orubus.exwa.features.ScheduleCommand
import app.orubus.exwa.features.WorkflowLedger
import app.orubus.exwa.features.WorkflowPolicy
import app.orubus.exwa.notify.BusinessRules
import org.json.JSONObject

internal fun checkAutomationPolicies(){
    val policy=WorkflowPolicy
    val json="""{"name":"Invoices","trigger":"keyword","condition":"invoice","actions":["log","notify","document"]}"""
    val pending=policy.draft(json)
    check(!pending.enabled && !policy.matches(pending,"","invoice","text",0))
    val approved=pending.copy(enabled=true)
    check(policy.matches(approved,"","New Invoice","text",0))
    check(policy.label(listOf(approved))=="Documents")
    val priority=policy.toggle(approved,"priority")
    check(priority.steps==listOf("log","notify","priority"))
    check(policy.label(listOf(approved,priority))=="Priority")
    check(!policy.valid(approved.copy(additional=listOf("notify","notify"))))
    check(!policy.valid(approved.copy(actionArg="/private")))
    check(runCatching{policy.draft(json.replace("document","send"))}.isFailure)
    check(runCatching{policy.draft(json.replace("keyword","contact"))}.isFailure)
    check(runCatching{policy.draft(json.replace("notify","priority"))}.isFailure)
    check(runCatching{policy.draft(json.replace("}",",\"script\":\"x\"}"))}.isFailure)
    val state=WorkflowLedger("first").reviewed(emptyList(),listOf(approved)).logged("Invoices",true,"matched",7)
    check(WorkflowLedger.decode("first",state.encode())==state)
    check(state.recentRuns(6)==0 && state.recentRuns(7)==1)
    check(state.recentRuns(86_400_006)==1 && state.recentRuns(86_400_007)==0)
    check(runCatching{WorkflowLedger.decode("second",state.encode())}.isFailure)
    check(runCatching{state.reviewed(emptyList(),listOf(approved))}.isFailure)
    check(runCatching{state.reviewed(state.rules,listOf(approved,approved))}.isFailure)
    val bounded=(0..220).fold(state){a,n->a.logged("rule",true,"ok",n.toLong())}
    check(bounded.runs.size==200 && bounded.runs.first().atMs==220L)
    val chat="123456@lid"
    val task=LocalJob(title="Reminder",due=10000L,recipient=chat,body="Meet at five")
    val backupTask=LocalJob(title="Recover",due=10000L,backup=true,every=60,notifyUser=false)
    check(LocalJob.decode(backupTask.encode())==backupTask)
    val plan="""{"title":"Save","minutes":60,"repeat":60,"theme":"","notify":false,"backup":true}"""
    check(LocalJob.proposal(plan,100).backup)
    check(runCatching{LocalJob.proposal(plan.replace("true","1"),100)}.isFailure)
    check(runCatching{LocalJob.proposal(plan.replace("}",",\"path\":\"/private\"}"),100)}.isFailure)
    check(runCatching{backupTask.copy(every=30)}.isFailure)
    check(runCatching{task.copy(backup=true)}.isFailure)
    val reminder=LocalJob(title="Walk",due=12000,every=15,last="execution detail")
    val personal=approved.copy(id="private-rule",trigger="contact",condition="123456@lid")
    val mixed=state.reviewed(state.rules,state.rules+personal)
    val snap=checkNotNull(AutomationBackup.capture(7,mixed,listOf(task,backupTask,reminder)))
    check(snap.schedules.single()==reminder.copy(enabled=false,last=""))
    check(snap.ledger.rules.single()==approved.copy(enabled=false) && snap.ledger.runs.isEmpty())
    check(snap.missingRules(state).isEmpty() && snap.missingSchedules(listOf(reminder)).isEmpty())
    check(snap.missingRules(WorkflowLedger("first")).single().enabled==false)
    check(AutomationBackup.decode("first",snap.encode())==snap)
    check(runCatching{AutomationBackup.decode("second",snap.encode())}.isFailure)
    check(runCatching{snap.missingRules(WorkflowLedger("second"))}.isFailure)
    check(runCatching{AutomationBackup.decode("first",snap.encode().also{
        it.getJSONArray("schedules").put(task.copy(enabled=false).encode())
    })}.isFailure)
    check(AutomationBackup.capture(9,WorkflowLedger("first"),listOf(task,backupTask))==null)
    val moved=checkNotNull(AutomationBackup.capture(11,mixed,listOf(reminder.after(reminder.due))))
    check(moved.prepend(listOf(snap))==listOf(moved))
    val rolling=(1..5).fold(emptyList<AutomationBackup>()){old,n->
        checkNotNull(AutomationBackup.capture(n.toLong(),mixed,listOf(reminder.copy(title="Walk $n")))).prepend(old)
    }
    check(rolling.map{it.created}==listOf(5L,4L,3L))
    check(ScheduleCommand.parse("pause Reminder",listOf(task))?.job==task)
    check(ScheduleCommand.parse("run Reminder",listOf(task))==null)
    check(ScheduleCommand.parse("resume Reminder",listOf(task.copy(enabled=false)))==null)
    check(ScheduleCommand.parse("delete Reminder",listOf(task,task.copy(id="other")))==null)
    check(ScheduleCommand.parse("run Reminder",listOf(task.copy(recipient="",body="")))?.verb=="run")
    val empty=ExwaPrefs.Options()
    check(task.canQueue(10000L,emptySet(),empty))
    check(!task.canQueue(9999L,emptySet(),empty))
    check(!task.canQueue(3610001L,emptySet(),empty))
    check(!task.copy(enabled=false).canQueue(10000L,emptySet(),empty))
    check(!task.canQueue(10000L,null,empty) && !task.canQueue(10000L,setOf(chat),empty))
    val hidden=ExwaPrefs.Options(JSONObject().put("$chat|private","true").toString())
    check(!task.canQueue(10000L,emptySet(),hidden))
    val rule=BusinessRules.Rule("hours","Open at 9",true,true)
    check(BusinessRules.safeRewrite("We open at 9.",rule))
    check(!BusinessRules.safeRewrite("We open at 8.",rule))
    check(!BusinessRules.safeRewrite("Open at 9. https://example.com",rule))
    val permit=ExwaPrefs.ReplyPermit("first",true,"grant1",true)
    check(permit!=permit.copy(grant="grant2") && permit!=permit.copy(owner="second"))
}
