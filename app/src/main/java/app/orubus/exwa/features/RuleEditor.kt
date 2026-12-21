package app.orubus.exwa.features

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.exwaActivity
import app.orubus.exwa.ui.screens.AiTask
import app.orubus.exwa.ui.screens.OrubusPlugin
import app.orubus.exwa.glass.LiquidAlertDialog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.UUID

@Composable
internal fun RuleEditor(store:FeatureStore,prefs:ExwaPrefs,ledger:WorkflowLedger){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val policy=WorkflowPolicy
    val rules=ledger.rules
    var review by remember{mutableStateOf<FeatureStore.Workflow?>(null)}
    var testing by remember{mutableStateOf<FeatureStore.Workflow?>(null)}
    val legacy by produceState(false){
        value=withContext(Dispatchers.IO){runCatching{store.hasUnboundRules()}.getOrDefault(false)}
    }
    var editor by remember{mutableStateOf<FeatureStore.Workflow?>(null)}
    var removing by remember{mutableStateOf<FeatureStore.Workflow?>(null)}
    var prompt by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    fun save(list:List<FeatureStore.Workflow>,event:String){
        if(busy)return
        busy=true
        error=""
        scope.launch{
            try{
                prefs.updateAutomation(ledger.owner){it.reviewed(rules,list).logged("Message rules",true,event)}
                review=null;editor=null;prompt=""
            }catch(e:CancellationException){throw e}
            catch(_:Exception){review=null;error="Couldn’t save changes. Check the account and try again."}
            finally{busy=false}
        }
    }
    Text("Message rules",style=MaterialTheme.typography.titleMedium)
    Text("Run locally on eligible incoming messages. Muted, private and hidden previews are excluded. Priority labels appear while the chat is unread.",
        style=MaterialTheme.typography.bodySmall)
    if(legacy)Text("Rules from earlier versions remain encrypted and paused because the account that created them can’t be verified.",
        style=MaterialTheme.typography.bodySmall)
    rules.forEach {rule->
        Column{
            FeatureRow(rule.name,listOf(rule.trigger,rule.condition,rule.steps.joinToString(" + ")).filter(String::isNotBlank).joinToString(" · "))
            Row(Modifier.horizontalScroll(rememberScrollState())){
                TextButton({editor=rule},enabled=!busy){Text("Edit")}
                TextButton({
                    if(rule.enabled)save(rules.map{if(it.id==rule.id)it.copy(enabled=false) else it},"Paused "+rule.name)
                    else review=rule.copy(enabled=true)
                },enabled=!busy){Text(if(rule.enabled)"Pause" else "Resume")}
                TextButton({testing=rule},enabled=!busy){Text("Test")}
                TextButton({removing=rule},enabled=!busy){Text("Delete",color=MaterialTheme.colorScheme.error)}
            }
        }
    }
    removing?.let{rule->
        LiquidAlertDialog(onDismissRequest={removing=null},title={Text("Delete rule?")},text={Text(rule.name)},
            confirmButton={TextButton({save(rules-rule,"Deleted "+rule.name);removing=null;if(editor?.id==rule.id)editor=null}){Text("Delete")}},
            dismissButton={TextButton({removing=null}){Text("Cancel")}})
    }
    if(editor==null && rules.size<48){
        OutlinedButton({editor=FeatureStore.Workflow(UUID.randomUUID().toString(),"","keyword","","log","",false)},enabled=!busy){Text("New rule")}
        FeatureInput(prompt,{prompt=it.take(400)},"Flag messages containing urgent")
        Text("Only this instruction goes to Orubus. You review each rule before enabling it.",style=MaterialTheme.typography.bodySmall)
        TextButton(enabled=!busy && prompt.isNotBlank(),onClick={
            busy=true
            error=""
            scope.launch{
                try{
                    val options=prefs.options.first()
                    if(!prefs.aiEnabled.first() || !options.on("guestRoute",default=true) ||
                        !options.on("deviceAI",default=true) || !options.on("deviceNotice")){
                        error="Enable Orubus and review the provider notice first."
                        return@launch
                    }
                    val instruction="""Draft a local message rule. Return JSON with exactly these four fields.
                        name (1-60 characters), trigger (message, keyword, schedule or media),
                        condition (empty for message, text fragment for keyword, local HH:mm-HH:mm hours for schedule,
                        or document, audio, ptt, sticker, video or image for media), actions (array of 1-3 unique strings
                        from log, notify, priority, follow-up, document. Use at most one label from priority, follow-up, document).
                        No sending, no code. Return {} for unsupported tasks. Request: $prompt"""
                    val result=OrubusPlugin.ask(requireNotNull(context.exwaActivity()),AiTask.Chat,instruction,"",null)
                    editor=policy.draft(result.text)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="No valid rule returned. Edit a rule manually or try another instruction."}
                finally{busy=false}
            }
        }){Text(if(busy)"Drafting…" else "Draft rule with Orubus")}
    }
    editor?.let{rule->
        FeatureInput(rule.name,{editor=rule.copy(name=it.take(60))},"Rule name")
        Text("When a message arrives",style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            policy.triggers.forEach {trigger->
                FilterChip(trigger==rule.trigger,{editor=rule.copy(trigger=trigger,condition="")},{Text(if(trigger=="schedule")"Local hours" else trigger)})
            }
        }
        if(rule.trigger=="media"){
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf("image","video","document","ptt","audio","sticker").forEach{kind->
                    FilterChip(rule.condition==kind,{editor=rule.copy(condition=kind)},{Text(if(kind=="ptt")"Voice note" else kind)})
                }
            }
        }else if(rule.trigger!="message")FeatureInput(rule.condition,{editor=rule.copy(condition=it.take(96))},when(rule.trigger){
            "schedule"->"Local hours, e.g. 22:00-07:00"
            "contact"->"Exact number with country code"
            else->"Message contains"
        })
        Text("Then · choose actions and up to one label",style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            policy.actions.forEach{action->
                FilterChip(action in rule.steps,{editor=policy.toggle(rule,action)},{Text(policy.classification(action)?.let{"Label · "+it}?:action)})
            }
        }
        Row{
            Button(enabled=!busy && policy.valid(rule),onClick={
                review=rule.copy(name=rule.name.trim(),condition=rule.condition.trim(),actionArg="",enabled=true)
            }){Text("Review")}
            TextButton(enabled=!busy && policy.valid(rule),onClick={testing=rule}){Text("Test")}
            TextButton({editor=null}){Text("Cancel")}
        }
    }
    review?.let{rule->
        LiquidAlertDialog(onDismissRequest={review=null},title={Text("Enable "+rule.name+"?")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(listOf(rule.trigger,rule.condition).filter(String::isNotBlank).joinToString(" · "))
                rule.steps.forEach{step->Text(when(step){
                    "notify"->"Post a notification on this phone"
                    "log"->"Record the match in the execution log"
                    else->"Apply label · "+policy.classification(step)
                })}
                Text("Runs locally. No messages are sent and no conversation content enters the log.",style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={TextButton(enabled=!busy,onClick={
            val next=if(rules.any{it.id==rule.id})rules.map{if(it.id==rule.id)rule else it} else rules+rule
            save(next,"Enabled "+rule.name)
        }){Text("Enable")}},dismissButton={TextButton(onClick={review=null}){Text("Back")}})
    }
    testing?.let{rule->
        var sample by remember{mutableStateOf("")}
        val probe=when(rule.trigger){
            "contact"->sample.trim().let{if('@' in it)it else it.removePrefix("+")+"@s.whatsapp.net"}
            else->""
        }
        val matches=policy.matches(rule.copy(enabled=true),probe,sample,
            if(rule.trigger=="media")sample.trim() else "text",policy.now())
        LiquidAlertDialog(onDismissRequest={testing=null},title={Text("Test "+rule.name)},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(rule.trigger=="schedule")Text("Using the current time on this phone")
                else FeatureInput(sample,{sample=it.take(400)},when(rule.trigger){
                    "contact"->"Phone number with country code"
                    "media"->"Media type, e.g. video"
                    else->"Sample incoming message"
                })
                Text(if(matches)"Would run · "+rule.steps.joinToString(" + ") else "No match")
                Text("This test never sends, posts or saves the sample.",style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={TextButton(onClick={testing=null}){Text("Done")}})
    }
    if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
}
