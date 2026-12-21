package app.orubus.exwa.features

import androidx.compose.material3.*
import androidx.compose.runtime.*
import app.orubus.exwa.glass.LiquidAlertDialog

/** Only exact, unambiguous local titles resolve. Never infer a phone number or text recipient. */
internal data class ScheduleCommand(val verb:String,val job:LocalJob){
    companion object{
        fun parse(raw:String,jobs:List<LocalJob>):ScheduleCommand?{
            val request=raw.trim()
            val verb=request.substringBefore(' ').lowercase()
            if(verb !in setOf("run","edit","delete","pause","resume"))return null
            val title=request.substringAfter(' ',"").trim()
            val job=jobs.singleOrNull{it.title.equals(title,true)}?:return null
            if(verb=="run" && job.recipient.isNotEmpty())return null
            if(verb=="resume" && (job.enabled || job.recipient.isNotEmpty()))return null
            if(verb=="pause" && !job.enabled)return null
            return ScheduleCommand(verb,job)
        }
    }
}

@Composable
internal fun ScheduleCommands(jobs:List<LocalJob>,busy:Boolean,apply:(ScheduleCommand)->Unit){
    var expanded by remember{mutableStateOf(false)}
    var instruction by remember{mutableStateOf("")}
    var review by remember{mutableStateOf<ScheduleCommand?>(null)}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Hide commands" else "Manage by name")}
    if(expanded){
        FeatureInput(instruction,{instruction=it.take(112)},"Pause Evening reminder")
        Text("Use pause, resume, run, edit or delete followed by the exact name. Commands stay on this phone. Review scheduled texts in their editor.",
            style=MaterialTheme.typography.bodySmall)
        val command=ScheduleCommand.parse(instruction,jobs)
        TextButton(enabled=!busy && command!=null,onClick={review=command}){Text("Review command")}
    }
    review?.let{command->
        LiquidAlertDialog(onDismissRequest={review=null},title={Text(command.verb.replaceFirstChar{it.uppercaseChar()}+" this schedule?")},
            text={Text(command.job.title+" · "+FeatureStore.fmtTime(command.job.due))},
            confirmButton={TextButton(enabled=!busy && command==ScheduleCommand.parse(instruction,jobs),onClick={
                review=null;instruction="";expanded=false;apply(command)
            }){Text("Continue")}},
            dismissButton={TextButton(onClick={review=null}){Text("Cancel")}})
    }
}
