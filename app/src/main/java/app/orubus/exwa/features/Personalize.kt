package app.orubus.exwa.features

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.ExwaPrefs
import app.orubus.exwa.ui.screens.notice
import app.orubus.exwa.ui.theme.Accent
import kotlinx.coroutines.launch

private val icons=listOf("Classic","Indigo","Forest")
private fun Context.alias(label:String)=ComponentName(packageName,"app.orubus.exwa.Launcher"+label)
private fun Context.currentIcon()=icons.drop(1).firstOrNull {
    packageManager.getComponentEnabledSetting(alias(it))==PackageManager.COMPONENT_ENABLED_STATE_ENABLED
}?:icons.first()

internal fun chooseIcon(ctx:Context,label:String) {
    require(label in icons)
    // MainActivity always stays enabled for notification and deep-link intents.
    fun set(name:String,on:Boolean)=ctx.packageManager.setComponentEnabledSetting(ctx.alias(name),
        if(on)PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP)
    set(label,true)
    icons.filterNot{it==label}.forEach{set(it,false)}
}

internal data class Look(val name:String,val color:Accent,val wall:String,val dark:String,val rounded:Boolean)
internal val looks=listOf(Look("Afterglow",Accent.LAVENDER,"Dusk","dark",true),
    Look("Tide",Accent.MINT,"Lagoon","dark",true),Look("Frost",Accent.BLURPLE,"Default","light",false),
    Look("Midnight",Accent.MOON,"Graphite","dark",false),Look("Classic",Accent.WHATSAPP,"Default","system",false))

@Composable
fun Personalize(prefs:ExwaPrefs) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val o by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    Section("Theme gallery")
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        looks.forEach {style->
            val bg=if(style.dark=="light")Color(0xffe9edff) else Color(0xff172233)
            Card(onClick={scope.launch {prefs.applyLook(style);ctx.notice(style.name+" applied")}},
                colors=CardDefaults.cardColors(containerColor=bg)) {
                Column(Modifier.width(124.dp).padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(58.dp,14.dp).background(Color.Gray.copy(.42f),CircleShape))
                    Box(Modifier.align(androidx.compose.ui.Alignment.End).size(74.dp,16.dp).background(style.color.primary,CircleShape))
                    Text(style.name,color=if(style.dark=="light")Color.Black else Color.White)
                }
            }
        }
    }
    Section("App icon")
    var icon by remember {mutableStateOf(ctx.currentIcon())}
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        icons.forEach {label-> FilterChip(selected=icon==label,label={Text(label)},onClick={
            runCatching {chooseIcon(ctx,label);icon=ctx.currentIcon()}
                .onFailure {ctx.notice("This launcher could not switch icons.")}
        })}
    }
    Text("Your launcher may take a moment to refresh or move the shortcut.",style=MaterialTheme.typography.bodySmall)
    Section("Reaction palette")
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        for(choice in listOf("Classic","Bright","Hearts")) {
            FilterChip(selected=(o?.get("emoji").orEmpty().ifBlank{"Classic"}==choice),
                onClick={scope.launch{prefs.option("emoji",choice)}},label={Text(choice)})
        }
    }
}
