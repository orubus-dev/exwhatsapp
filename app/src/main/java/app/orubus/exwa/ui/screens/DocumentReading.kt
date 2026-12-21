package app.orubus.exwa.ui.screens

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.*
import java.io.File

internal enum class DocumentMode { Zoom, Scroll, Listen }

internal class DocumentReading(private val context:Context, val file:File, val state:LazyListState) {
    private val settings=context.getSharedPreferences("document_reading",Context.MODE_PRIVATE)
    var mode by mutableStateOf(DocumentMode.Zoom)
    var playing by mutableStateOf(false)
    var setup by mutableStateOf(false)
    var remoteAllowed by mutableStateOf(false)
    var voice by mutableStateOf<MicrosoftReader?>(null)
    var volume by mutableFloatStateOf(settings.getFloat("volume",1f).coerceIn(0f,1f))
    var rate by mutableFloatStateOf(settings.getFloat("rate",1f).coerceIn(.5f,2f))
    var pitch by mutableFloatStateOf(settings.getFloat("pitch",1f).coerceIn(.5f,1.5f))
    var speed by mutableFloatStateOf(settings.getFloat("scroll",24f).coerceIn(4f,120f))
    var index by mutableIntStateOf(-1)
    var start by mutableIntStateOf(0)
    var end by mutableIntStateOf(0)
    var generation by mutableIntStateOf(0)
    var scrollTarget:Int?=null
    var adjusting by mutableStateOf(false)
    private var resumeAfterAdjustment=false
    var canRead by mutableStateOf(false)
    var canScroll by mutableStateOf(false)

    fun beginAdjustment(){
        if(!adjusting){
            resumeAfterAdjustment=playing
            playing=false
            adjusting=true
        }
    }
    fun save(){
        settings.edit().putFloat("volume",volume).putFloat("rate",rate)
            .putFloat("pitch",pitch).putFloat("scroll",speed).apply()
        if(adjusting && resumeAfterAdjustment)playing=true
        adjusting=false
        resumeAfterAdjustment=false
        generation++
    }
    fun pause(){
        playing=false
        resumeAfterAdjustment=false
        scrollTarget=null
    }
    fun reset(){
        pause()
        index=-1
        start=0
        end=0
    }
    fun select(next:DocumentMode){
        reset()
        mode=next
    }
    fun move(to:Int){
        index=to.coerceIn(0,(state.layoutInfo.totalItemsCount-1).coerceAtLeast(0))
        start=0
        end=0
        generation++
    }
    fun toggle(){
        if(playing){pause();return}
        if(mode==DocumentMode.Listen && index<0) move(state.firstVisibleItemIndex)
        playing=true
    }

    suspend fun scroll(speedScale:Float){
        val jump=scrollTarget
        scrollTarget=null
        if(jump!=null)state.scrollToItem(jump)
        else if(!state.canScrollForward && state.canScrollBackward)state.scrollToItem(0)
        state.scroll {
            var last=withFrameNanos{it}
            while(playing && state.canScrollForward){
                val now=withFrameNanos{it}
                val seconds=(now-last).coerceIn(0L,80_000_000L)/1_000_000_000f
                scrollBy(speedScale*speed*seconds)
                last=now
            }
        }
        pause()
    }

    suspend fun speak(content:DocumentPreview){
        val operation=generation
        if(voice!=null && !remoteAllowed)throw DocumentSpeechProblem("Enable exporting to use an online reader.")
        val manager=context.getSystemService(AudioManager::class.java)
            ?:throw DocumentSpeechProblem("Audio output is unavailable.")
        val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(readingAudio)
            .setOnAudioFocusChangeListener({ if(it<0)pause() },Handler(Looper.getMainLooper())).build()
        if(manager.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            throw DocumentSpeechProblem("Audio is in use. Try again after the call.")
        val remote=voice
        val phone=if(remote==null)PhoneReader(context) else null
        try{
            phone?.ready()
            val pdf=content.pages>0
            val header=if(!pdf && content.note.isNotBlank())1 else 0
            val count=if(pdf)content.pages else content.rows.size+header
            var spoken=false
            var blankPages=0
            while(playing && generation==operation && index in 0 until count){
                currentCoroutineContext().ensureActive()
                val row=index
                val text=if(pdf && Build.VERSION.SDK_INT>=35)withContext(Dispatchers.IO){
                    readPageText(file,row)
                }else content.rows.getOrNull(row-header).orEmpty()
                if(text.isNotBlank()){
                    blankPages=0
                    val visible=state.layoutInfo.visibleItemsInfo.firstOrNull{it.index==row}
                    if(visible==null || visible.offset<0 ||
                        visible.offset+visible.size>state.layoutInfo.viewportEndOffset-state.layoutInfo.afterContentPadding)
                        state.scrollToItem(row)
                    if(start !in text.indices)start=0
                    while(playing && start<text.length){
                        val offset=start
                        val limit=readerChunkEnd(text,offset)
                        val part=text.substring(offset,limit)
                        end=limit
                        if(part.isNotBlank()){
                            if(remote!=null)remote.read(part,volume,rate,pitch)
                            else phone!!.read(part,volume,rate,pitch){a,b->
                                if(generation==operation && index==row && a in 0 until b && b<=part.length){
                                    start=offset+a
                                    end=offset+b
                                }
                            }
                            if(!playing || generation!=operation)return
                            spoken=true
                        }
                        start=limit
                    }
                }else if(pdf && ++blankPages>=5){
                    throw DocumentSpeechProblem("No readable text on these pages. Move to a page containing text.")
                }
                index=row+1
                start=0
                end=0
            }
            if(!playing || generation!=operation)return
            if(!spoken)context.notice("No readable text here.")
            reset()
        }finally{
            try{phone?.close()}finally{manager.abandonAudioFocusRequest(focus)}
        }
    }
}

// Split long PDF pages at a nearby word boundary and never cut a UTF-16 pair.
internal fun readerChunkEnd(text:String,start:Int):Int{
    val stop=(start+600).coerceAtMost(text.length)
    if(stop==text.length)return stop
    for(i in stop-1 downTo start+400)if(text[i].isWhitespace())return i+1
    return if(text[stop-1].isHighSurrogate())stop-1 else stop
}

@RequiresApi(35)
private fun readPageText(file:File,page:Int)=readPdf(file){pdf->
    pdf.openPage(page).use { p->
        buildString{
            for(block in p.textContents){
                if(length>=64*1024)break
                appendLine(block.text.take(64*1024-length))
            }
        }
    }
}

@Composable
internal fun rememberDocumentReading(file:File,content:DocumentPreview?,state:LazyListState,allowExport:Boolean):DocumentReading{
    val context=LocalContext.current
    val reader=remember(file,state){DocumentReading(context.applicationContext,file,state)}
    val pixels=LocalDensity.current.density
    val dragged by state.interactionSource.collectIsDraggedAsState()
    val canScroll=content!=null && (content.rows.isNotEmpty() || content.pages>0)
    val canRead=content!=null && (content.rows.isNotEmpty() || (content.pages>0 && Build.VERSION.SDK_INT>=35))
    SideEffect{
        reader.canRead=canRead
        reader.canScroll=canScroll
        reader.remoteAllowed=allowExport
        if(!allowExport && reader.voice!=null){
            reader.pause()
            reader.voice=null
            reader.setup=false
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE){reader.pause()}
    LaunchedEffect(dragged){if(dragged)reader.reset()}
    LaunchedEffect(content,reader,reader.playing,reader.generation){
        if(reader.playing && content!=null)try{
            when(reader.mode){
                DocumentMode.Scroll->reader.scroll(pixels)
                DocumentMode.Listen->reader.speak(content)
                DocumentMode.Zoom->reader.pause()
            }
        }catch(cancel:CancellationException){
            currentCoroutineContext().ensureActive()
            reader.pause()
        }catch(e:Exception){
            reader.pause()
            context.notice((e as? DocumentSpeechProblem)?.message?:"Unable to continue reading.")
        }
    }
    return reader
}
