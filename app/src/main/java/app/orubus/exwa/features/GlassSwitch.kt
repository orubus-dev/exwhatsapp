package app.orubus.exwa.features

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.orubus.exwa.data.ExwaPrefs
import kotlinx.coroutines.launch

val LocalMotion = staticCompositionLocalOf { true }

@Composable
fun GlassSwitch(checked:Boolean,onCheckedChange:((Boolean)->Unit)?=null) {
    val motion=LocalMotion.current
    val travel by animateFloatAsState(if(checked) 1f else 0f,
        if(motion) tween(410,easing=CubicBezierEasing(.26f,.03f,.26f,1f)) else snap(),label="thumb")
    val light by animateFloatAsState(if(checked) 1f else 0f,
        if(motion) tween(275) else snap(),label="tint")
    // The leading edge leaves first. The trailing edge catches up as it arrives.
    val width=24f+9f*(1f-kotlin.math.abs(2f*travel-1f))
    val left=3f+(50f-width)*travel
    val track=lerp(MaterialTheme.colorScheme.onSurface.copy(alpha=.17f),Color(0xFF24B85F),light)
    val capsule=RoundedCornerShape(50)
    val touch=if(onCheckedChange!=null) Modifier.toggleable(checked,role=Role.Switch,onValueChange=onCheckedChange) else Modifier
    Box(Modifier.then(touch).size(56.dp,48.dp),contentAlignment=Alignment.Center) {
        Box(Modifier.size(56.dp,30.dp).background(Brush.verticalGradient(listOf(
            lerp(track,Color.White,.10f),track,lerp(track,Color.Black,.055f))),capsule)
            .border(.6.dp,Color.White.copy(.21f),capsule)) {
            Box(Modifier.offset(x=left.dp,y=3.dp).size(width.dp,24.dp).shadow(3.dp,capsule)
                .background(Brush.verticalGradient(listOf(Color.White,Color(0xFFF8F9FC))),capsule))
        }
    }
}

@Composable
fun GlassRow(title:String,subtitle:String,checked:Boolean,onChange:(Boolean)->Unit) {
    val haptic=LocalHapticFeedback.current
    val cs=MaterialTheme.colorScheme
    val shape=RoundedCornerShape(21.dp)
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(Brush.linearGradient(listOf(cs.surfaceVariant.copy(.5f),cs.surfaceVariant.copy(.26f))))
        .border(.7.dp,cs.onSurface.copy(.08f),shape)
        .toggleable(checked,role=Role.Switch) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onChange(it) }
        .padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end=14.dp)) {
            Text(title,fontWeight=FontWeight.SemiBold,fontSize=15.sp,color=cs.onSurface)
            if(subtitle.isNotBlank()) Text(subtitle,fontSize=12.sp,lineHeight=17.sp,color=cs.onSurfaceVariant)
        }
        GlassSwitch(checked)
    }
}

@Composable
fun OptionRow(prefs:ExwaPrefs,key:String,title:String,caption:String="",default:Boolean=false,chat:String="") {
    val o by prefs.options.collectAsStateWithLifecycle(initialValue=null)
    val scope=rememberCoroutineScope()
    Spacer(Modifier.height(8.dp))
    GlassRow(title,caption,o?.on(key,chat,default) ?: default) { v ->
        if(o!=null) scope.launch { prefs.option(key,v,chat) }
    }
}
@Composable
fun Section(name:String) {
    Text(name,color=MaterialTheme.colorScheme.primary,fontSize=14.sp,fontWeight=FontWeight.Bold,
        modifier=Modifier.padding(top=22.dp,bottom=6.dp,start=6.dp))
}
@Composable
fun PrivacyOptions(prefs:ExwaPrefs) {
    OptionRow(prefs,"inactive","Inactive delivery receipts","Acknowledge new messages as inactive. Other devices and WhatsApp can still show two ticks.",true)
    OptionRow(prefs,"clear_display","Clear display","Float chat controls over the wallpaper and hide document controls while reading.",false)
    OptionRow(prefs,"contactPresence","Contact activity","Show online and last seen in open chats when shared by WhatsApp.",true)
    OptionRow(prefs,"typing","Hide typing","Keep text composition private.",true)
    OptionRow(prefs,"recording","Hide recording","Keep microphone activity private.",true)
    OptionRow(prefs,"played","Hide played receipts","Listen without sending a played receipt from exwa.",true)
    Section("Updates")
    OptionRow(prefs,"anonymous","Anonymous viewing","Skip status read receipts on this device.",true)
    OptionRow(prefs,"keepStatus","Anti-delete status","Keep received text until its usual 24-hour expiry.",true)
    Spacer(Modifier.height(10.dp))
    Text("WhatsApp still receives delivery confirmations. Other linked devices can send their own read receipts. View-once contents stay hidden.",
        fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable
fun ToolSettings(prefs:ExwaPrefs,back:()->Unit) {
    FeatureScreen("Customize exwa",back) {
        Personalize(prefs)
        Section("Appearance")
        OptionRow(prefs,"motion","Fluid switches","Stretch and glide with the system animation speed.",true)
        OptionRow(prefs,"compact","Compact conversations","Tighter bubbles and smaller type.")
        OptionRow(prefs,"round","Rounded bubbles","Use pill-shaped message corners.")
        OptionRow(prefs,"serif","Serif text","Change the message font.")
        OptionRow(prefs,"nav","Orubus shortcut","Show Orubus beside the navigation tabs.",true)
        OptionRow(prefs,"hideStatusBar","Immersive view","Swipe from an edge to reveal system controls.",true)
        OptionRow(prefs,"chatIcon","Speech bubble alerts","Use a monochrome message notification icon.")
        OptionRow(prefs,"updatesTab","Updates tab",default=true)
        OptionRow(prefs,"groupsTab","Groups tab",default=true)
        OptionRow(prefs,"callsTab","Calls tab",default=true)
        OptionRow(prefs,"labels","Navigation labels","Show tab names when space permits.",!app.orubus.exwa.ui.screens.LocalIos.current)
        Section("Orubus and automation")
        OptionRow(prefs,"business","Business replies","Only exact keyword rules you save in Chat details can reply. One reply per chat every 10 minutes.",true)
        Section("Conversation tools")
        listOf("pins" to "Pin messages","collect" to "Collections and bookmarks","custom" to "Custom reactions",
            "copy" to "Select part of a message","local" to "Local edits","undo" to "Undo local deletion",
            "export" to "Export text and media","forward" to "Select and forward text","translate" to "Translate with Orubus",
            "speech" to "Read aloud","quick" to "Custom quick replies","smart" to "Suggested replies",
            "calendar" to "Reminders and group events","gallery" to "Conversation media","drafts" to "Save status drafts",
            "saveStatus" to "Save status text and media","timeline" to "Chronological updates").forEach { (key,title) ->
            OptionRow(prefs,key,title,default=key!="timeline")
        }
        OptionRow(prefs,"split","Split long status drafts","Choose each part separately before sharing.",true)
        OptionRow(prefs,"studio","Media studio","Show photo and document tools.",true)
        OptionRow(prefs,"categorize","Automatic categories","Filter by conversations containing a recent question.",true)
        OptionRow(prefs,"pip","Picture in picture","Continue a video outside exwa where supported.",true)
        OptionRow(prefs,"speed","Video speed controls",default=true)
        OptionRow(prefs,"statusHoldSpeed","Hold to speed up Status","Hold the lower half for 2×, 2.5× or 3×. Drag down to lock speed. Hold the upper half to pause. Drag sideways below to seek or above to change status.",true)
        OptionRow(prefs,"soundClip","Photo with sound","Make an eight-second square MP4 in Media studio.",true)
        OptionRow(prefs,"statusMedia","Photo and video status","Choose a file and review the audience before posting.",true)
        OptionRow(prefs,"polls","Group reply polls","Use visible numbered replies to vote. Count the latest matching reply from each participant.",true)
        OptionRow(prefs,"batch","Batch downloads","Save media from one conversation or group in a ZIP.",true)
        OptionRow(prefs,"transcribe","Transcribe voice notes","Offline English recognition for up to five minutes. Open a voice note’s menu.",true)
        OptionRow(prefs,"compress","Video compressor","Show local MP4 conversion in Media studio.",true)
        Section("Calls")
        OptionRow(prefs,"callBanner","Incoming call card","Show a card in exwa when an incoming call alert is active.",true)
        OptionRow(prefs,"calls","Direct exwa calls","Voice and video between updated exwa devices. Keep exwa open during calls.",true)
        OptionRow(prefs,"silentUnknown","Silence unverified callers","Only alert for exact saved numbers. Requires Contacts permission.")
        OptionRow(prefs,"silentVoice","Silence voice calls","Suppress incoming voice alerts in exwa.")
        OptionRow(prefs,"silentVideo","Silence video calls","Suppress incoming video alerts in exwa.")
        OptionRow(prefs,"hideMedia","Hide media previews","Keep media captions out of notifications.")
        Spacer(Modifier.height(60.dp))
    }
}
