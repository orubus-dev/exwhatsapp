package app.orubus.exwa.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.*
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.orubus.exwa.ui.theme.LocalPal
import kotlinx.coroutines.*

internal enum class VoicePhase { Idle, Listening, Thinking, Speaking, Paused }
internal fun voicePrompt(results:List<String>?):String? =
    results?.firstOrNull{it.isNotBlank()}?.trim()?.takeIf{it.length<=4000}

// Derived from the DuckAI 0.2.0 voice loop. On speakerphone, reject
// partial transcripts of our own answer before letting speech interrupt it.
internal fun spokenWords(value:String)=value.replace(Regex("[*#`_]+"),"").replace(Regex("\\s+")," ").trim()
internal fun userInterrupted(answer:String,words:String):Boolean{
    fun normalized(s:String)=s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
    val heard=normalized(words)
    return ' ' in heard && !normalized(answer).contains(heard)
}

// Speech and audio focus belong to this foreground composition only. A session
// number invalidates callbacks from a recognizer or player that has been stopped.
@Composable
internal fun OrubusVoice(exit:()->Unit,respond:suspend (String)->String){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val currentReply by rememberUpdatedState(respond)
    val palette=LocalPal.current
    var phase by remember{mutableStateOf(VoicePhase.Idle)}
    var transcript by remember{mutableStateOf("")}
    var note by remember{mutableStateOf("")}
    var amplitude by remember{mutableFloatStateOf(0f)}
    var recognizer by remember{mutableStateOf<SpeechRecognizer?>(null)}
    var engine by remember{mutableStateOf<TextToSpeech?>(null)}
    var ready by remember{mutableStateOf(false)}
    var generation by remember{mutableIntStateOf(0)}
    var work by remember{mutableStateOf<Job?>(null)}
    var foreground by remember{mutableStateOf(true)}
    var handsFree by remember{mutableStateOf(false)}
    val handler=remember{Handler(Looper.getMainLooper())}
    val audio=remember{ctx.getSystemService(AudioManager::class.java)}
    var focus by remember{mutableStateOf<AudioFocusRequest?>(null)}
    fun releaseFocus(){
        focus?.let{audio?.abandonAudioFocusRequest(it)}
        focus=null
    }
    fun stop(reason:String=""){
        generation++
        work?.cancel()
        work=null
        recognizer?.destroy()
        recognizer=null
        engine?.stop()
        releaseFocus()
        amplitude=0f
        phase=VoicePhase.Paused
        note=reason
    }
    fun listen(overlap:Boolean=false){
        if(!foreground || !ready)return
        if(overlap){
            if(!handsFree || phase!=VoicePhase.Speaking || recognizer!=null)return
        }else stop()
        if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            note="Enable microphone permission to talk."
            return
        }
        val ticket=generation
        try{
            val mic=if(Build.VERSION.SDK_INT>=31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            else if(SpeechRecognizer.isRecognitionAvailable(ctx))SpeechRecognizer.createSpeechRecognizer(ctx)
            else {stop("No speech recognition service is installed.");return}
            recognizer=mic
            val spoken=if(overlap)transcript else ""
            if(!overlap){phase=VoicePhase.Listening;transcript=""}
            fun active()=ticket==generation && phase==VoicePhase.Listening && foreground && recognizer===mic
            fun interrupt(words:String){
                if(ticket!=generation || !foreground || phase!=VoicePhase.Speaking || recognizer!==mic ||
                    !handsFree || !userInterrupted(spoken,words))return
                phase=VoicePhase.Listening
                engine?.stop()
                releaseFocus()
                transcript=words
            }
            mic.setRecognitionListener(object:RecognitionListener{
                override fun onReadyForSpeech(params:Bundle?)=Unit
                override fun onBeginningOfSpeech()=Unit
                override fun onEndOfSpeech()=Unit
                override fun onBufferReceived(buffer:ByteArray?)=Unit
                override fun onEvent(eventType:Int,params:Bundle?)=Unit
                override fun onRmsChanged(rmsdB:Float){
                    if(active() && rmsdB.isFinite())amplitude=(rmsdB/10f).coerceIn(0f,1f)
                }
                override fun onPartialResults(partial:Bundle?){
                    val words=voicePrompt(partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))?:return
                    if(overlap)interrupt(words)
                    if(active())transcript=words
                }
                override fun onError(code:Int){
                    if(active())stop(when(code){
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS->"Allow microphone access and try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,SpeechRecognizer.ERROR_NO_MATCH->"I didn’t catch that. Tap the mic to try again."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY->"The microphone is busy."
                        else->"Voice input unavailable. Try again or type your question."
                    })
                }
                override fun onResults(results:Bundle?){
                    val text=voicePrompt(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                    if(overlap && text!=null)interrupt(text)
                    if(!active())return
                    if(text==null){stop("Try a shorter question.");return}
                    phase=VoicePhase.Thinking
                    transcript=text
                    amplitude=0f
                    recognizer=null
                    mic.destroy()
                    work=scope.launch{
                        try{
                            val answer=currentReply(text)
                            ensureActive()
                            if(ticket!=generation || !foreground)return@launch
                            transcript=answer
                            val attributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                            val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                                .setAudioAttributes(attributes).setOnAudioFocusChangeListener({change->
                                    if(change<0 && generation==ticket)stop("Audio interrupted.")
                                },handler).build()
                            if(audio?.requestAudioFocus(request)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
                                stop("Audio unavailable. Your answer is in the chat.");return@launch
                            }
                            focus=request
                            phase=VoicePhase.Speaking
                            engine?.setAudioAttributes(attributes)
                            if(handsFree)handler.postDelayed({
                                if(ticket==generation && phase==VoicePhase.Speaking)listen(true)
                            },1500)
                            val parts=spokenWords(answer).ifBlank{answer}.chunked(minOf(TextToSpeech.getMaxSpeechInputLength(),3500))
                            for((i,part) in parts.withIndex()){
                                val id=if(i==parts.lastIndex)"$ticket" else "$ticket/$i"
                                if(engine?.speak(part,TextToSpeech.QUEUE_ADD,null,id)!=TextToSpeech.SUCCESS){
                                    stop("Speech unavailable. Read the reply in chat.");break
                                }
                            }
                        }catch(e:CancellationException){throw e}
                        catch(_:com.orubus.duckai.DuckEngine.BusyException){if(ticket==generation)stop("Orubus is busy. Try again shortly.")}
                        catch(_:Exception){if(ticket==generation)stop("Couldn’t complete this turn. Check your connection and guest allowance.")}
                    }
                }
            })
            mic.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply{
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
            })
        }catch(_:Exception){stop("Couldn’t start the microphone. You can still type.")}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it && foreground)listen() else note="Microphone access is needed for voice chat."
    }
    DisposableEffect(ctx){
        var live=true
        val tts=runCatching{TextToSpeech(ctx.applicationContext){status->
            handler.post{if(live){
                ready=status==TextToSpeech.SUCCESS
                if(!ready)note="No speech output available. Check Android speech settings."
            }}
        }}.getOrNull()
        engine=tts
        if(tts==null)note="Speech output unavailable."
        tts?.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
            override fun onStart(id:String?)=Unit
            override fun onDone(id:String?){handler.post{
                if(live && id==generation.toString() && phase==VoicePhase.Speaking){
                    releaseFocus()
                    phase=VoicePhase.Idle
                    if(handsFree && foreground)listen()
                }
            }}
            override fun onError(id:String?){handler.post{
                if(live && id?.substringBefore('/')==generation.toString())stop("Couldn’t speak this reply.")
            }}
        })
        onDispose{live=false;foreground=false;stop();tts?.shutdown();engine=null;handler.removeCallbacksAndMessages(null)}
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP){foreground=false;stop("Paused while EXWA was in the background.")}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME){foreground=true}
    BackHandler{stop();exit()}
    val highlight by animateColorAsState(if(phase==VoicePhase.Paused)palette.textDim else MaterialTheme.colorScheme.primary,label="Voice color")
    val size by animateFloatAsState(1f+amplitude*.16f,label="Mic level")
    Column(Modifier.fillMaxSize().background(palette.bg).systemBarsPadding().padding(horizontal=20.dp,vertical=12.dp),
        horizontalAlignment=Alignment.CenterHorizontally){
        Text("Orubus Voice",color=palette.text,style=MaterialTheme.typography.titleLarge)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.Center){
            Box(Modifier.padding(16.dp).size(144.dp).scale(size).background(highlight.copy(.1f),CircleShape),contentAlignment=Alignment.Center){
                CompanionFace(Modifier.size(112.dp),thinking=phase==VoicePhase.Thinking,answering=phase==VoicePhase.Speaking)
            }
            Text(if(phase==VoicePhase.Idle)"Tap the mic to talk" else phase.name,color=highlight,style=MaterialTheme.typography.titleMedium)
            Text(note.ifBlank{transcript.ifBlank{"Android handles speech and may use its network service. Each finished question goes to Orubus as text."}},
                Modifier.padding(14.dp),color=palette.text,textAlign=TextAlign.Center)
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Hands-free follow-ups",Modifier.padding(end=12.dp),color=palette.text)
            Switch(checked=handsFree,onCheckedChange={
                handsFree=it
                if(!it && phase==VoicePhase.Speaking){recognizer?.destroy();recognizer=null}
            })
        }
        Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceEvenly){
            FilledIconButton(onClick={
                if(phase==VoicePhase.Listening)stop("Microphone paused.")
                else if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)listen()
                else permission.launch(Manifest.permission.RECORD_AUDIO)
            },enabled=ready && phase!=VoicePhase.Thinking,modifier=Modifier.size(60.dp)){
                if(phase==VoicePhase.Listening)Icon(Icons.Default.MicOff,"Pause microphone")
                else Icon(Icons.Default.Mic,if(phase==VoicePhase.Speaking)"Interrupt and speak" else "Start speaking")
            }
            if(phase==VoicePhase.Speaking || phase==VoicePhase.Thinking)
                FilledTonalIconButton(onClick={stop()},modifier=Modifier.size(60.dp)){Icon(Icons.Default.Stop,"Stop")}
            FilledIconButton(onClick={stop();exit()},colors=IconButtonDefaults.filledIconButtonColors(containerColor=MaterialTheme.colorScheme.error),
                modifier=Modifier.size(60.dp)){Icon(Icons.Default.CallEnd,"End voice chat")}
        }
    }
}
