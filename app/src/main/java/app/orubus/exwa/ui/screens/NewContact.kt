package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.LiquidDropdownMenu as DropdownMenu

import app.orubus.exwa.data.CoreBus
import kotlinx.coroutines.*
import android.app.Activity
import android.content.Intent
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.orubus.exwa.ui.components.*

@Composable
internal fun NewContact(seed:String,close:()->Unit,saved:(String,String?)->Unit) {
    val codes=listOf("234","1","44","233","27","254","91","49","33","971","61","20","237","225","256","255","250","232")
    val phone=internationalNumber(seed)
    var first by rememberSaveable{mutableStateOf(if(seed.none(Char::isDigit))seed else "")}
    var last by rememberSaveable{mutableStateOf("")}
    var email by rememberSaveable{mutableStateOf("")}
    var code by rememberSaveable{mutableStateOf(codes.firstOrNull{phone?.startsWith(it)==true} ?: "")}
    var digits by rememberSaveable{mutableStateOf(phone?.removePrefix(code) ?: seed.filter(Char::isDigit))}
    var expanded by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    var pending by rememberSaveable{mutableStateOf("")}
    var verified by rememberSaveable{mutableStateOf("")}
    var lid by rememberSaveable{mutableStateOf("")}
    var lookup by remember{mutableStateOf("")}
    var checking by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val editor=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){r->
        if(r.resultCode==Activity.RESULT_OK && pending.isNotBlank())saved(pending,lid.takeIf{pending==verified})
        pending=""
    }
    FullPage(close){
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            ExwaTopBar("New contact",onBack=close)
            OutlinedTextField(first,{first=it.take(80)},Modifier.fillMaxWidth(),singleLine=true,label={Text("First name")})
            OutlinedTextField(last,{last=it.take(80)},Modifier.fillMaxWidth(),singleLine=true,label={Text("Last name")})
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Box(Modifier.width(106.dp)){
                    OutlinedTextField(code,{code=it.filter(Char::isDigit).take(3)},singleLine=true,
                        prefix={Text("+")},label={Text("Code")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),
                        trailingIcon={TextButton({expanded=true},Modifier.width(36.dp),contentPadding=PaddingValues(0.dp)){Text("▾")}})
                    DropdownMenu(expanded,{expanded=false}){
                        codes.forEach{c->DropdownMenuItem(text={Text("+$c")},onClick={code=c;expanded=false})}
                    }
                }
                OutlinedTextField(digits,{digits=it.filter(Char::isDigit).take(15)},Modifier.weight(1f),singleLine=true,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),label={Text("Phone number")})
            }
            OutlinedTextField(email,{email=it.take(200)},Modifier.fillMaxWidth(),singleLine=true,label={Text("Email (optional)")})
            val number=internationalNumber("+"+code+digits)
            val name=(first.trim()+" "+last.trim()).trim()
            LaunchedEffect(number){
                if(number!=verified){verified="";lid="";lookup=""}
            }
            Text("Choose where to save in Android Contacts. Check this number to open its chat after saving.")
            TextButton(enabled=number!=null && !checking && code.isNotBlank() && digits.isNotEmpty(),onClick={
                val n=number?:return@TextButton
                checking=true
                lookup=""
                verified=""
                scope.launch{
                    try {
                        val result=withTimeoutOrNull(12000){
                            CoreBus.request("contacts.registration",org.json.JSONObject().put("number",n))
                        }
                        if(result?.optBoolean("ok")==true){
                            val details=result.getJSONObject("result")
                            check(details.getString("jid")==n+"@s.whatsapp.net" && details.getBoolean("registered"))
                            verified=n
                            lid=details.optString("lid")
                        }else lookup=n
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){lookup=n}
                    finally{checking=false}
                }
            }){Text(if(checking)"Checking…" else "Check on WhatsApp")}
            if(verified.isNotEmpty() && verified==number) Text("Registered on WhatsApp")
            else if(lookup.isNotEmpty() && lookup==number) Text("Couldn’t confirm registration. You can still save this contact.")
            if(error)Text("No contact editor available.",color=MaterialTheme.colorScheme.error)
            Button(onClick={
                val n=number ?: return@Button
                val intent=Intent(Intent.ACTION_INSERT,ContactsContract.Contacts.CONTENT_URI)
                    .putExtra(ContactsContract.Intents.Insert.NAME,name)
                    .putExtra(ContactsContract.Intents.Insert.PHONE,"+"+n)
                    .putExtra("finishActivityOnSaveCompleted",true)
                if(email.isNotBlank())intent.putExtra(ContactsContract.Intents.Insert.EMAIL,email.trim())
                pending=n
                runCatching{editor.launch(intent)}.onFailure{pending="";error=true}
            },enabled=!checking && number!=null && code.isNotBlank() && digits.isNotEmpty() && name.isNotEmpty() && pending.isBlank(),
                modifier=Modifier.fillMaxWidth()){Text("Continue to Contacts")}
        }
    }
}
