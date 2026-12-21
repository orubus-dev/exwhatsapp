package app.orubus.exwa.ui.screens

import app.orubus.exwa.glass.ExwaField as OutlinedTextField

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import android.provider.ContactsContract
import android.provider.ContactsContract.Intents.Insert
import android.telephony.TelephonyManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.orubus.exwa.glass.LiquidAlertDialog
import app.orubus.exwa.ui.components.ExwaTopBar
import kotlinx.coroutines.launch
import java.util.Locale

internal fun contactEditorIntent(name:String,number:String,email:String,organization:String,google:String?):Intent {
    require(internationalNumber("+$number")==number && name.isNotBlank())
    return Intent(Intent.ACTION_INSERT,ContactsContract.Contacts.CONTENT_URI).apply {
        putExtra(Insert.NAME,name)
        putExtra(Insert.PHONE,"+$number")
        putExtra(Insert.PHONE_TYPE,ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        putExtra("finishActivityOnSaveCompleted",true)
        if(email.isNotBlank())putExtra(Insert.EMAIL,email.trim())
        if(organization.isNotBlank())putExtra(Insert.COMPANY,organization.trim())
        // Leave device storage and other writable providers to Contacts.
        // Never guess a local account name or enumerate accounts ourselves.
        if(!google.isNullOrBlank())putExtra(Insert.EXTRA_ACCOUNT,Account(google,"com.google"))
    }
}

@Composable
private fun DialingPicker(current:String,close:()->Unit,pick:(String)->Unit) {
    var filter by remember {mutableStateOf("")}
    val locale=Locale.getDefault()
    val choices=remember(locale){
        dialingRegions.keys.map{it to regionLabel(it,locale)}.sortedBy{it.second.lowercase(locale)}
    }
    val shown=remember(choices,filter){
        val term=filter.trim()
        choices.filter{(iso,name)->term.isEmpty() || name.contains(term,true) || iso.equals(term,true) ||
            dialingRegions.getValue(iso).startsWith(term.removePrefix("+"))}
    }
    LiquidAlertDialog(onDismissRequest=close,title={Text("Country or region")},text={
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(filter,{filter=it.take(64)},Modifier.fillMaxWidth(),singleLine=true,
                label={Text("Name or calling code")})
            if(shown.isEmpty())Text("No matches")
            LazyColumn(Modifier.heightIn(max=360.dp)) {
                items(shown,key={it.first}){(iso,name)->
                    Row(Modifier.fillMaxWidth().clickable{pick(iso)}.heightIn(min=48.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(name,Modifier.weight(1f).padding(end=6.dp))
                        if(current==iso)Icon(Icons.Filled.Check,"Selected",Modifier.size(20.dp))
                        Text(" +"+dialingRegions.getValue(iso))
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Cancel")}})
}

@Composable
internal fun NewContact(seed:String,close:()->Unit,saved:(String,String?)->Unit) {
    val ctx=LocalContext.current
    val preferred=remember{
        val sim=runCatching{ctx.getSystemService(TelephonyManager::class.java)?.simCountryIso}.getOrNull()
        listOf(sim.orEmpty(),Locale.getDefault().country).map{it.uppercase(Locale.ROOT)}
            .firstOrNull{it in dialingRegions}.orEmpty()
    }
    val initial=remember(seed){parseDialingInput(seed,preferred)}
    var first by rememberSaveable{mutableStateOf(if(seed.none(Char::isDigit))seed.take(80) else "")}
    var last by rememberSaveable{mutableStateOf("")}
    var email by rememberSaveable{mutableStateOf("")}
    var organization by rememberSaveable{mutableStateOf("")}
    var region by rememberSaveable{mutableStateOf(initial?.first ?: preferred)}
    var digits by rememberSaveable{mutableStateOf(initial?.second ?: seed.takeIf{v->v.all{it in "0123456789 ()-"}}?.filter(Char::isDigit).orEmpty())}
    var expanded by rememberSaveable{mutableStateOf(false)}
    var google by rememberSaveable{mutableStateOf<String?>(null)}
    var error by remember{mutableStateOf("")}
    var pending by rememberSaveable{mutableStateOf("")}
    var verified by rememberSaveable{mutableStateOf("")}
    var lid by rememberSaveable{mutableStateOf("")}
    var lookup by remember{mutableStateOf("")}
    var checking by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val number=remember(digits,region){contactNumber(region,digits)}
    val name=(first.trim()+" "+last.trim()).trim()
    val validEmail=email.isBlank() || android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()
    val editor=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){r->
        val submitted=pending
        pending=""
        if(r.resultCode==Activity.RESULT_OK && submitted.isNotBlank())
            saved(submitted,lid.takeIf{submitted==verified})
        else error="Save wasn’t confirmed. Your draft is still here."
    }
    val accountPicker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){r->
        if(r.resultCode==Activity.RESULT_OK) {
            val selected=r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            if(!selected.isNullOrBlank() && r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)=="com.google"){
                google=selected
                error=""
            } else error="Choose a storage location in Contacts."
        }
    }
    fun requestGoogle(){
        runCatching{
            accountPicker.launch(AccountManager.newChooseAccountIntent(null,null,arrayOf("com.google"),null,null,null,null))
        }.onFailure{error="Google account selection is unavailable. Choose a location in Contacts."}
    }
    FullPage(close){
        if(expanded)DialingPicker(region,{expanded=false}){region=it;expanded=false}
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            ExwaTopBar("New contact",onBack=close)
            OutlinedTextField(first,{first=it.take(80)},Modifier.fillMaxWidth(),singleLine=true,label={Text("First name")})
            OutlinedTextField(last,{last=it.take(80)},Modifier.fillMaxWidth(),singleLine=true,label={Text("Last name")})
            OutlinedButton(onClick={expanded=true},enabled=!checking,modifier=Modifier.fillMaxWidth()){
                Text(if(region.isEmpty())"Choose country or region" else regionLabel(region),Modifier.weight(1f))
                dialingRegions[region]?.let{Text("+$it")}
                Icon(Icons.Filled.ArrowDropDown,null)
            }
            OutlinedTextField(digits,{raw->
                error=""
                val parsed=parseDialingInput(raw,region)
                if(parsed!=null){region=parsed.first;digits=parsed.second}
                else if(raw.startsWith("+") && raw.length<=18 && raw.drop(1).all{it in "0123456789 ()-"})digits=raw
                else if(raw.length<=30 && raw.all{it in "0123456789 ()-"})digits=raw.filter(Char::isDigit)
                else error="Enter a number without extensions or paste a complete international number."
            },Modifier.fillMaxWidth(),singleLine=true,enabled=!checking,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),label={Text("Phone number")})
            if(number!=null)Text("+$number",style=MaterialTheme.typography.bodyLarge)
            TextButton(enabled=number!=null && !checking && pending.isEmpty(),onClick={
                val n=number?:return@TextButton
                checking=true
                verified="";lookup="";lid="";error=""
                scope.launch{
                    try {
                        val result=checkSingleContact(n)
                        if(result!=null){verified=n;lid=result}else lookup=n
                    }finally{checking=false}
                }
            }){Text(if(checking)"Checking…" else "Check on WhatsApp")}
            if(verified.isNotEmpty() && verified==number)Text("Registered on WhatsApp. Chat opens after a confirmed save.")
            else if(lookup.isNotEmpty() && lookup==number)Text("Couldn’t confirm registration. You can still save this contact.")
            OutlinedTextField(email,{email=it.take(200)},Modifier.fillMaxWidth(),singleLine=true,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email),isError=!validEmail,label={Text("Email (optional)")})
            OutlinedTextField(organization,{organization=it.take(120)},Modifier.fillMaxWidth(),singleLine=true,
                label={Text("Company (optional)")})
            Text("Save to",style=MaterialTheme.typography.titleMedium)
            Text(google?:"Phone or another account in Android Contacts",style=MaterialTheme.typography.bodyMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(google==null,onClick={google=null},label={Text("Choose in Contacts")})
                FilterChip(google!=null,onClick={requestGoogle()},label={Text("Google account")})
            }
            Text("Confirm the number and storage location in Contacts.",style=MaterialTheme.typography.bodySmall)
            if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
            Button(onClick={
                val n=number ?: return@Button
                pending=n
                runCatching{editor.launch(contactEditorIntent(name,n,email,organization,google))}
                    .onFailure{pending="";error="Couldn’t open Android Contacts."}
            },enabled=!checking && number!=null && validEmail && name.isNotEmpty() && pending.isBlank(),
                modifier=Modifier.fillMaxWidth()){Text("Continue to Contacts")}
        }
    }
}
