package app.orubus.exwa

import app.orubus.exwa.glass.headerIcon

import app.orubus.exwa.glass.LiquidAlertDialog as AlertDialog

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.AtomicFile
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.ui.screens.ClipPlayer
import app.orubus.exwa.ui.screens.notice
import java.io.File
import kotlinx.coroutines.*

// One UI and one engine process per slot. No account can retarget a running
// socket or change its path, even when a previous request is still in flight.
object Accounts {
    const val MAX=3
    var slot=1
        private set
    val range=1..MAX
    fun slotOf(name:String,base:String):Int=when(name) {
        base,"$base:engine"->1
        "$base:account2","$base:engine2"->2
        "$base:account3","$base:engine3"->3
        else->error("Unknown account process")
    }
    private var engineProcess=false
    // Android SQLite must never open the writer's file in the native writer
    // process. Closing an unrelated descriptor can release process-wide locks.
    fun historyFile(ctx:Context):File = files(ctx).resolve(
        if(engineProcess)"verified75.db" else "exwa75.db"
    )
    fun init(ctx:Context) {
        val process=if(android.os.Build.VERSION.SDK_INT>=28)Application.getProcessName()
        else ctx.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
            .first{it.pid==android.os.Process.myPid()}.processName
        engineProcess=process.startsWith(ctx.packageName+":engine")
        slot=slotOf(process,ctx.packageName)
    }
    fun root(base:File,id:Int=slot):File {
        require(id in range)
        return if(id==1)base else base.resolve("account"+id)
    }
    fun files(ctx:Context)=root(ctx.filesDir).apply{check(isDirectory || mkdirs() || isDirectory)}
    fun scoped(value:String)=if(slot==1)value else "a"+slot+"_"+value
    fun activity(n:Int=slot)=when(n){1->MainActivity::class.java;2->SecondAccount::class.java;3->ThirdAccount::class.java;else->error("Unknown account")}
    fun service(n:Int=slot)=when(n){1->ExEngineService::class.java;2->SecondEngine::class.java;3->ThirdEngine::class.java;else->error("Unknown account")}
    fun player()=when(slot){2->SecondPlayer::class.java;3->ThirdPlayer::class.java;else->ClipPlayer::class.java}

    data class Profile(val number:Int,val last:String,val linked:Boolean,val fingerprint:String)
    private fun marker(ctx:Context,name:String)=ctx.noBackupFilesDir.resolve("account-"+name)
    private fun read(ctx:Context,name:String)=runCatching {marker(ctx,name).readText()}.getOrDefault("")
    private fun write(ctx:Context,name:String,data:String){
        if(read(ctx,name)==data)return
        val f=AtomicFile(marker(ctx,name))
        val stream=f.startWrite()
        try {stream.write(data.toByteArray());f.finishWrite(stream)}
        catch(e:Exception){f.failWrite(stream);throw e}
    }
    fun current(ctx:Context)=read(ctx,"active").toIntOrNull()?.takeIf{it in range}?:1
    fun activate(ctx:Context)=write(ctx,"active",slot.toString())
    internal fun hash(phone:String)=java.security.MessageDigest.getInstance("SHA-256")
        .digest(phone.filter{it in '0'..'9'}.toByteArray()).joinToString(""){"%02x".format(it)}
    fun publish(ctx:Context,phone:String,linked:Boolean) {
        val digits=phone.filter{it in '0'..'9'}
        if(digits.length in 7..15)write(ctx,slot.toString(),digits.takeLast(4)+"|"+linked+"|"+hash(digits))
    }
    fun profiles(ctx:Context)=range.mapNotNull {n->
        val parts=read(ctx,n.toString()).split('|')
        if(parts.size!=3 || parts[0].length!=4 || parts[2].length!=64)null
        else Profile(n,parts[0],parts[1]=="true",parts[2])
    }
    fun existing(ctx:Context,phone:String)=profiles(ctx).firstOrNull {it.number!=slot && it.fingerprint==hash(phone)}
    fun switch(ctx:Context,n:Int) {
        val host=ctx.exwaActivity() ?:return
        if(n==slot || n !in range)return
        runCatching {
            host.startActivity(Intent(host,activity(n)).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            host.finish()
        }.onFailure {ctx.notice("Couldn’t open that account. Your current session is unchanged.")}
    }
}

class SecondAccount:MainActivity()
class ThirdAccount:MainActivity()
class SecondEngine:ExEngineService()
class ThirdEngine:ExEngineService()
class SecondPlayer:ClipPlayer()
class ThirdPlayer:ClipPlayer()

class AccountLauncher:Activity() {
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        startActivity(Intent(this,Accounts.activity(Accounts.current(this))).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

@Composable
fun AccountButton(pairing:Boolean=false,enabled:Boolean=true) {
    var opened by remember {mutableStateOf(false)}
    if(pairing)TextButton(onClick={opened=true},enabled=enabled) {
        Text("Accounts · "+Accounts.slot,color=if(enabled)Color.White else Color.Gray)
    } else IconButton(onClick={opened=true},modifier=Modifier.headerIcon(),enabled=enabled) {
        app.orubus.exwa.ui.screens.LineSymbol("You",androidx.compose.material3.MaterialTheme.colorScheme.onSurface,"Switch account "+Accounts.slot)
    }
    if(opened) AccountDialog{opened=false}
}

@Composable
fun AccountDialog(close:()->Unit) {
    val ctx=LocalContext.current
    val profiles by produceState<List<Accounts.Profile>?>(null) {
        value=withContext(Dispatchers.IO){Accounts.profiles(ctx)}
    }
    AlertDialog(onDismissRequest=close,title={Text("Switch account")},text={
        Column(verticalArrangement=Arrangement.spacedBy(9.dp)) {
            Text("Switch without logging out. Each account has its own history, settings and link.",style=MaterialTheme.typography.bodyMedium)
            val rows=profiles
            if(rows==null)LinearProgressIndicator()
            else {
                val next=Accounts.range.firstOrNull {n->n!=Accounts.slot && rows.none{it.number==n}}
                Accounts.range.forEach { n->
                    val profile=rows.firstOrNull {it.number==n}
                    val active=n==Accounts.slot
                    if(active || profile!=null || n==next) {
                        val add=profile==null && !active
                        Surface(onClick={close();if(!active)Accounts.switch(ctx,n)},
                            shape=androidx.compose.foundation.shape.RoundedCornerShape(19.dp),
                            color=if(active)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                            Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                                Icon(if(add)Icons.Filled.Add else Icons.Filled.AccountCircle,null)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(if(add)"Add account" else "Account "+n,fontWeight=FontWeight.Bold)
                                    Text(when{
                                        profile!=null -> "•••• "+profile.last+if(profile.linked)" · Linked" else " · Link again"
                                        add->"Use another number"
                                        else->"Ready to link"
                                    },style=MaterialTheme.typography.bodySmall)
                                }
                                if(active)Icon(Icons.Filled.Check,"Current account")
                            }
                        }
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
}
