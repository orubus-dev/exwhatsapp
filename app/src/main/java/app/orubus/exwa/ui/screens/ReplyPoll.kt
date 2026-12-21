package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.orubus.exwa.data.HistoryReader
import app.orubus.exwa.data.Message
import kotlinx.coroutines.CancellationException

// Intentionally readable in clients without a poll renderer. The original
// message ID binds votes to one question even if two polls have identical text.
internal data class ReplyPoll(val question:String,val choices:List<String>) {
    val valid get()=question.length in 1..180 && choices.size in 2..10 &&
        choices.all{it.length in 1..80} && choices.distinctBy{it.lowercase()}.size==choices.size &&
        (choices+question).none {line->line.isBlank() || line.any {it.isISOControl()}}
    fun encode():String {
        require(valid)
        return (listOf(PREFIX+question)+choices.mapIndexed{i,s->(i+1).toString()+". "+s}+RULE).joinToString("\n")
    }
    companion object {
        private const val PREFIX="📊 Poll · "
        private const val RULE="Reply to this message with one number. Your latest visible vote counts."
        fun parse(s:String):ReplyPoll? {
            if(s.length>1600 || !s.startsWith(PREFIX) || !s.endsWith(RULE))return null
            val lines=s.lines()
            val p=ReplyPoll(lines.first().removePrefix(PREFIX),lines.drop(1).dropLast(1).map{it.substringAfter(". ","")})
            return p.takeIf{it.valid && it.encode()==s}
        }
    }
}

@Composable
internal fun PollDraft(close:()->Unit,prepare:(String)->Unit) {
    var q by remember {mutableStateOf("")}
    var opts by remember {mutableStateOf("")}
    val poll=ReplyPoll(q.trim(),opts.lines().map{it.trim()}.filter{it.isNotEmpty()})
    AlertDialog(onDismissRequest=close,title={Text("New reply poll")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Text("Votes are visible group replies. Long-press the sent poll to see results.")
            OutlinedTextField(q,{q=it.take(180)},label={Text("Question")},singleLine=true)
            OutlinedTextField(opts,{opts=it.take(820)},label={Text("One option per line")},minLines=3,maxLines=10)
            Text("2 to 10 unique options, up to 80 characters each.",style=MaterialTheme.typography.labelSmall)
        }
    },confirmButton={TextButton(enabled=poll.valid,onClick={prepare(poll.encode())}){Text("Review draft")}},
        dismissButton={TextButton(onClick=close){Text("Cancel")}})
}

@Composable
internal fun PollResults(history:HistoryReader,message:Message,canVote:Boolean,close:()->Unit,prepare:(String)->Unit) {
    val poll=ReplyPoll.parse(message.body) ?: return
    var results by remember(message.id) {mutableStateOf<IntArray?>(null)}
    var error by remember {mutableStateOf(false)}
    LaunchedEffect(message.id){
        while(true) {
            try {results=history.votes(message.chatId,message.id,poll.choices.size);error=false}
            catch(e:CancellationException){throw e}
            catch(_:Exception){error=true}
            kotlinx.coroutines.delay(5000)
        }
    }
    AlertDialog(onDismissRequest=close,title={Text(poll.question,maxLines=3)},text={
        Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState())) {
            val tally=results
            if(error)Text("Unable to refresh results.")
            if(tally==null && !error)LinearProgressIndicator()
            if(tally!=null) {
                val total=tally.sum()
                Text("Visible votes · "+total)
                poll.choices.forEachIndexed {i,label->
                    TextButton(enabled=canVote,onClick={prepare((i+1).toString())},modifier=Modifier.fillMaxWidth()) {
                        Text(label,Modifier.weight(1f));Text(tally[i].toString())
                    }
                    LinearProgressIndicator(progress={tally[i].toFloat()/total.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
                }
                Text(if(canVote)"Tap an option to draft a public reply. Only replies available on this device are counted."
                    else "Finish your current draft before voting.")
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
}
