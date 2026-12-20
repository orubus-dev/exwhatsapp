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
internal fun RuleEditor(store:FeatureStore,prefs:ExwaPrefs){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val policy=WorkflowPolicy
    var rules by remember{mutableStateOf(store.workflows())}
    var editor by remember{mutableStateOf<FeatureStore.Workflow?>(null)}
    var removing by remember{mutableStateOf<FeatureStore.Workflow?>(null)}
    var prompt by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    fun save(list:List<FeatureStore.Workflow>){
        store.saveWorkflows(list)
        rules=store.workflows()
        error=if(rules==list)"" else "Couldn’t save changes"
    }
    Text("Message rules",style=MaterialTheme.typography.titleMedium)
    Text("Run locally on eligible incoming messages. Muted, private and hidden previews are excluded. Priority labels appear while the chat is unread.",
        style=MaterialTheme.typography.bodySmall)
    rules.forEach {rule->
        Column{
            FeatureRow(rule.name,listOf(rule.trigger,rule.condition,rule.action).filter(String::isNotBlank).joinToString(" · "))
            Row(Modifier.horizontalScroll(rememberScrollState())){
                TextButton({editor=rule},enabled=!busy){Text("Edit")}
                TextButton({save(rules.map{if(it.id==rule.id)it.copy(enabled=!it.enabled) else it})},
                    enabled=rule.enabled || policy.valid(rule)){Text(if(rule.enabled)"Pause" else "Resume")}
                TextButton({removing=rule}){Text("Delete",color=MaterialTheme.colorScheme.error)}
            }
        }
    }
    removing?.let{rule->
        LiquidAlertDialog(onDismissRequest={removing=null},title={Text("Delete rule?")},text={Text(rule.name)},
            confirmButton={TextButton({save(rules-rule);removing=null;if(editor?.id==rule.id)editor=null}){Text("Delete")}},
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
                    val instruction="""Draft a local message rule. Return JSON with exactly four string fields.
                        name (1-60 characters), trigger (message, keyword, schedule or media),
                        condition (empty for message, text fragment for keyword, local HH:mm-HH:mm hours for schedule,
                        or document, audio, ptt, sticker, video or image for media), action (log, notify, priority, follow-up or document).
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
        Text("Then",style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            policy.actions.forEach{action->
                FilterChip(rule.action==action,{editor=rule.copy(action=action)},{Text(policy.classification(action)?.let{"Label · "+it}?:action)})
            }
        }
        Row{
            Button(enabled=policy.valid(rule),onClick={
                val value=rule.copy(name=rule.name.trim(),condition=rule.condition.trim(),actionArg="",enabled=true)
                save(rules.filterNot{it.id==rule.id}+value)
                if(error.isEmpty()){editor=null;prompt=""}
            }){Text("Save and enable")}
            TextButton({editor=null}){Text("Cancel")}
        }
    }
    if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
}
