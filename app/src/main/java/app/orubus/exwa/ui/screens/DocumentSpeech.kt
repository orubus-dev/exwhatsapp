package app.orubus.exwa.ui.screens

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Xml
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.StringWriter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

internal val readingAudio: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

internal class DocumentSpeechProblem(message:String):Exception(message)

// Only the current viewer owns these credentials. Never save them in preferences,
// bundles, logs, document metadata or the Android media cache.
internal class MicrosoftReader(val region:String,val voice:String,val token:String){
    companion object {
        fun valid(region:String,voice:String,token:String):Boolean =
            region.matches(Regex("[a-z][a-z0-9]{1,35}")) &&
                voice.matches(Regex("[a-z]{2,3}-[A-Z]{2}-[A-Za-z0-9-]{2,60}Neural")) &&
                token.length in 32..8192 && token.all{it.code in 33..126}
    }
    init { require(valid(region,voice,token)) }

    internal fun ssml(text:String,speed:Float,pitch:Float):String{
        val out=StringWriter()
        val xml=Xml.newSerializer()
        xml.setOutput(out)
        val lang=voice.split("-").take(2).joinToString("-")
        xml.startTag(null,"speak").attribute(null,"version","1.0")
            .attribute(null,"xmlns","http://www.w3.org/2001/10/synthesis")
            .attribute(null,"xml:lang",lang)
        xml.startTag(null,"voice").attribute(null,"name",voice)
        fun percent(value:Float):String {
            val change=((value-1f)*100).roundToInt()
            return (if(change>=0)"+" else "")+change+"%"
        }
        xml.startTag(null,"prosody").attribute(null,"rate",percent(speed)).attribute(null,"pitch",percent(pitch))
        xml.text(text)
        xml.endTag(null,"prosody").endTag(null,"voice").endTag(null,"speak")
        xml.flush()
        return out.toString()
    }

    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(25,TimeUnit.SECONDS).build()
    }

    private suspend fun speech(text:String,speed:Float,pitch:Float):ByteArray {
        val request=Request.Builder().url("https://$region.tts.speech.microsoft.com/cognitiveservices/v1")
            .header("Authorization","Bearer $token")
            .header("X-Microsoft-OutputFormat","audio-24khz-48kbitrate-mono-mp3")
            .header("User-Agent","EXWA-DocumentReader")
            .post(ssml(text,speed,pitch).toRequestBody("application/ssml+xml".toMediaType())).build()
        return suspendCancellableCoroutine { cont ->
            val call=client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException){
                    if(cont.isActive)cont.resumeWithException(DocumentSpeechProblem("Couldn’t reach Microsoft Speech. Check your connection."))
                }
                override fun onResponse(call:Call,response:Response){
                    val bytes=runCatching {
                        response.use { res->
                            if(!res.isSuccessful)throw DocumentSpeechProblem(when(res.code){
                                401,403->"Microsoft Speech needs a valid access token for this region."
                                429->"Microsoft Speech is busy. Try again later."
                                else->"Check the Microsoft Speech voice and region."
                            })
                            val source=requireNotNull(res.body).source()
                            require(!source.request(2_000_001L))
                            source.readByteArray().also{require(it.isNotEmpty())}
                        }
                    }
                    if(cont.isActive)cont.resumeWith(bytes)
                }
            })
        }
    }

    suspend fun read(text:String,volume:Float,speed:Float,pitch:Float,started:()->Unit={}){
        val bytes=speech(text,speed,pitch)
        val audio=MediaPlayer()
        try{
            audio.setAudioAttributes(readingAudio)
            audio.setDataSource(VoiceSource(bytes))
            audio.setVolume(volume,volume)
            suspendCancellableCoroutine<Unit>{cont->
                audio.setOnCompletionListener { if(cont.isActive)cont.resume(Unit) }
                audio.setOnErrorListener { _,_,_->
                    if(cont.isActive)cont.resumeWithException(DocumentSpeechProblem("Couldn’t play the spoken audio."))
                    true
                }
                audio.setOnPreparedListener {
                    if(cont.isActive)runCatching{it.start();started()}.onFailure{e->cont.resumeWithException(e)}
                }
                audio.prepareAsync()
            }
        }finally{
            audio.release()
            bytes.fill(0)
        }
    }
}

internal class PhoneReader(private val context:Context):AutoCloseable{
    private val main=Handler(Looper.getMainLooper())
    private var engine:TextToSpeech?=null
    private var sequence=0

    suspend fun ready(){
        val status=withTimeout(12_000L){
            suspendCancellableCoroutine<Int>{cont->
                engine=TextToSpeech(context.applicationContext){result->
                    main.post{if(cont.isActive)cont.resume(result)}
                }
            }
        }
        val tts=engine?:throw DocumentSpeechProblem("No phone reader installed.")
        if(status!=TextToSpeech.SUCCESS)throw DocumentSpeechProblem("Enable a text-to-speech engine in Android settings.")
        tts.setAudioAttributes(readingAudio)
        if(tts.voice?.isNetworkConnectionRequired!=false){
            val local=tts.voices.orEmpty().filter{!it.isNetworkConnectionRequired && "notInstalled" !in it.features.orEmpty()}
                .firstOrNull{it.locale.language==java.util.Locale.getDefault().language}
            if(local==null || tts.setVoice(local)!=TextToSpeech.SUCCESS)
                throw DocumentSpeechProblem("Install an offline voice in Android text-to-speech settings.")
        }
    }

    suspend fun read(text:String,volume:Float,speed:Float,pitch:Float,range:(Int,Int)->Unit){
        val tts=checkNotNull(engine)
        tts.setPitch(pitch)
        tts.setSpeechRate(speed)
        val id=(++sequence).toString()
        val params=Bundle().apply{putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME,volume)}
        suspendCancellableCoroutine<Unit>{cont->
            tts.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                override fun onStart(utteranceId:String?)=Unit
                override fun onRangeStart(utteranceId:String?,start:Int,end:Int,frame:Int){
                    main.post{if(utteranceId==id && cont.isActive)range(start,end)}
                }
                override fun onDone(utteranceId:String?){
                    main.post{if(utteranceId==id && cont.isActive)cont.resume(Unit)}
                }
                override fun onError(utteranceId:String?){
                    main.post{if(utteranceId==id && cont.isActive)cont.resumeWithException(DocumentSpeechProblem("The phone reader stopped. Check your voice settings."))}
                }
                override fun onStop(utteranceId:String?,interrupted:Boolean)=onError(utteranceId)
            })
            if(tts.speak(text,TextToSpeech.QUEUE_FLUSH,params,id)!=TextToSpeech.SUCCESS)
                cont.resumeWithException(DocumentSpeechProblem("Couldn’t start the phone reader."))
        }
    }
    override fun close(){
        engine?.stop()
        engine?.shutdown()
        engine=null
    }
}
