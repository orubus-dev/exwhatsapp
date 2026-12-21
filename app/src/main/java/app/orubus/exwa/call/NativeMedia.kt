package app.orubus.exwa.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Base64
import app.orubus.exwa.data.CoreBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/** PCM16 mono. AudioRecord can return any number of samples in a nonblocking
 * read. Do not pad short reads or reuse half a frame across a mute. */
internal class CallPcm {
    companion object {
        const val RATE = 16_000
        const val SAMPLES = RATE * 60 / 1000
        const val BYTES = SAMPLES * 2
        // A decoder may emit a partial 20 or 40 ms block. The microphone
        // path below always sends complete 60 ms blocks.
        fun validPlayout(size: Int) = size == 320 || size == 640 || size == SAMPLES
        fun decode(encoded: String): ShortArray? {
            if (encoded.length !in 4..(BYTES * 4 / 3) || encoded.length % 4 != 0) return null
            val raw = try { Base64.decode(encoded, Base64.NO_WRAP) }
            catch (_: IllegalArgumentException) { return null }
            if (raw.size % 2 != 0 || !validPlayout(raw.size / 2)) return null
            val decoded = ShortArray(raw.size / 2)
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(decoded)
            return decoded
        }
    }

    private val pcm = ShortArray(SAMPLES)
    private var count = 0

    fun reset() {
        pcm.fill(0)
        count = 0
    }

    fun capture(read: (ShortArray, Int, Int) -> Int): String? {
        val remaining = SAMPLES - count
        val readCount = read(pcm, count, remaining)
        check(readCount in 0..remaining)
        count += readCount
        if (count < SAMPLES) return null
        val raw = ByteBuffer.allocate(BYTES).order(ByteOrder.LITTLE_ENDIAN)
        raw.asShortBuffer().put(pcm)
        reset()
        return Base64.encodeToString(raw.array(), Base64.NO_WRAP)
    }
}

/** A short write must not truncate a syllable or stall video delivery. Cap
 * pending audio to avoid growing latency on a slow Bluetooth route. */
internal class CallPlayout {
    private val frames = ArrayDeque<ShortArray>()
    private var offset = 0

    fun pump(frame: ShortArray?, write: (ShortArray, Int, Int) -> Int) {
        if (frame != null) {
            require(CallPcm.validPlayout(frame.size))
            if (frames.size >= 3) {
                frames.removeFirst()
                offset = 0
            }
            frames.addLast(frame)
        }
        while (frames.isNotEmpty()) {
            val head = frames.first
            val remaining = head.size - offset
            val written = write(head, offset, remaining)
            check(written in 0..remaining)
            offset += written
            if (offset < head.size) return
            frames.removeFirst()
            offset = 0
        }
    }
}

private class CallAudio(private val context: Context) {
    private val effects = mutableListOf<AudioEffect>()
    private var mic: AudioRecord? = null
    private var track: AudioTrack? = null
    private val input = CallPcm()
    private val output = CallPlayout()
    private var micRecovered = false
    private var trackRecovered = false

    private fun format(mask: Int) = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(CallPcm.RATE).setChannelMask(mask).build()

    private fun effect(make: () -> AudioEffect?) {
        runCatching {
            val effect = make() ?: return
            effects.add(effect)
            effect.setEnabled(true)
        }
    }

    private fun openMic(): AudioRecord {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException()
        val mask = AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(CallPcm.RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0)
        val source = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(format(mask))
            .setBufferSizeInBytes(maxOf(min, CallPcm.BYTES * 3)).build()
        mic = source
        check(source.state == AudioRecord.STATE_INITIALIZED)
        effect { AcousticEchoCanceler.create(source.audioSessionId) }
        effect { NoiseSuppressor.create(source.audioSessionId) }
        source.startRecording()
        check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        return source
    }

    private fun openTrack(): AudioTrack {
        val mask = AudioFormat.CHANNEL_OUT_MONO
        val min = AudioTrack.getMinBufferSize(CallPcm.RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0)
        val speaker = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format(mask))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, CallPcm.BYTES * 2)).build()
        track = speaker
        check(speaker.state == AudioTrack.STATE_INITIALIZED)
        speaker.play()
        return speaker
    }

    fun capture(): String? {
        val source = mic ?: openMic()
        return input.capture { pcm, offset, length ->
            val count = source.read(pcm, offset, length, AudioRecord.READ_NON_BLOCKING)
            // A route switch can invalidate the audio objects. Reopen once
            // on the following tick and fail if the replacement is dead too.
            if (count == AudioRecord.ERROR_DEAD_OBJECT && !micRecovered) {
                micRecovered = true
                stopCapture()
                0
            } else {
                if (count > 0) micRecovered = false
                count
            }
        }
    }

    fun play(frame: ShortArray?) {
        output.pump(frame) { pcm, offset, length ->
            val count = (track ?: openTrack()).write(pcm, offset, length, AudioTrack.WRITE_NON_BLOCKING)
            if (count == AudioTrack.ERROR_DEAD_OBJECT && !trackRecovered) {
                trackRecovered = true
                stopPlayback()
                0
            } else {
                if (count > 0) trackRecovered = false
                count
            }
        }
    }

    fun stopCapture() {
        input.reset()
        val rec = mic ?: return
        mic = null
        runCatching { rec.stop() }
        effects.forEach { runCatching { it.release() } }
        effects.clear()
        runCatching { rec.release() }
    }

    fun close() {
        stopCapture()
        stopPlayback()
    }

    private fun stopPlayback() {
        val speaker = track ?: return
        track = null
        runCatching { speaker.pause() }
        runCatching { speaker.flush() }
        runCatching { speaker.release() }
    }
}

/** One serial media pump per acknowledged call. The host owns audio focus,
 * routes, call lifecycle and the camera. Never record while ringing. */
internal class NativeMedia(
    ctx: Context,
    private val token: String,
    private val video: NativeVideo?,
    private val onState: (String) -> Unit,
    private val failure: (String) -> Unit
) {
    private val context = ctx.applicationContext
    private val closed = AtomicBoolean()
    private val lock = Any()
    private val remoteKeyframe = AtomicBoolean()
    private var audio: CallAudio? = null
    @Volatile private var worker: Job? = null
    private class Mute(val value: Boolean)
    @Volatile private var desired = Mute(false)

    fun requestRemoteKeyframe() {
        remoteKeyframe.set(true)
    }

    fun mute(value: Boolean) {
        if (closed.get() || value == desired.value) return
        desired = Mute(value)
        // Stop locally before waiting for the engine, including on audio focus loss.
        if (value) synchronized(lock) { audio?.stopCapture() }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker?.cancel()
        release()
    }

    private fun release() = synchronized(lock) {
        audio?.close()
        audio = null
    }

    private suspend fun report(callback: (String) -> Unit, value: String) =
        withContext(Dispatchers.Main.immediate) { if (!closed.get()) callback(value) }

    suspend fun run() = coroutineScope {
        if (closed.get() || worker != null) return@coroutineScope
        worker = launch(Dispatchers.IO) {
            var reason = "The call connection was interrupted."
            try {
                val exchange = CoreBus.callFrames(token)
                var state = ""
                // Lab evidence counts packets only. Never log call content or identifiers.
                var audioIn=0
                var audioOut=0
                var videoIn=0
                var videoOut=0
                var sampleAt=0L
                var previousDrops=0L
                var nextReport=SystemClock.elapsedRealtime()+3000
                var muted = false
                while (!closed.get()) {
                    currentCoroutineContext().ensureActive()
                    val tick = SystemClock.elapsedRealtime()
                    val command = desired
                    if (command.value != muted) {
                        reason = "Couldn’t update the microphone. The call was stopped."
                        val reply = withTimeoutOrNull(2500) {
                            CoreBus.request("calls.mute", JSONObject().put("token", token).put("muted", command.value))
                        }
                        if (reply?.optString("error") == "Call ended") {
                            release()
                            report(onState, "ended")
                            break
                        }
                        check(reply?.optBoolean("ok") == true)
                        muted = command.value
                    }

                    val frame = JSONObject()
                    if (state == "connected") {
                        reason = "Microphone unavailable. Check permission and close other recording apps."
                        val pcm = synchronized(lock) {
                            if (closed.get() || muted || command !== desired) null
                            else (audio ?: CallAudio(context).also { audio = it }).capture()
                        }
                        reason = "Couldn’t access call video."
                        if(video!=null && tick>=sampleAt){
                            frame.put("sampleVideo",true)
                            sampleAt=tick+1000
                        }
                        video?.poll()?.let {
                            frame.put("video", it.video).put("rotation", it.rotation).put("captureUs",it.captureUs)
                        }
                        if (remoteKeyframe.getAndSet(false)) frame.put("requestKeyframe", true)
                        if (pcm != null && command === desired) frame.put("audio", pcm)
                    }
                    if (closed.get()) break
                    reason = "The call connection was interrupted."
                    val response = withTimeoutOrNull(2500) { exchange(frame) }
                    if (response?.optString("error") == "Call ended") {
                        release()
                        report(onState, "ended")
                        break
                    }
                    check(response?.optBoolean("ok") == true)
                    val result = checkNotNull(response?.optJSONObject("result"))
                    val next = result.optString("state")
                    if(app.orubus.exwa.BuildConfig.DEBUG){
                        if(result.has("audio"))audioIn++
                        if(frame.has("audio"))audioOut++
                        if(result.has("video"))videoIn++
                        if(frame.has("video"))videoOut++
                        if(tick>=nextReport){
                            android.util.Log.i("ExwaMedia","PCM in=$audioIn out=$audioOut AVC in=$videoIn out=$videoOut")
                            nextReport=tick+3000
                        }
                    }
                    val justConnected=next=="connected" && next!=state
                    if (next != state) {
                        when (next) {
                            "connected" -> video?.requestKeyframe()
                            "connecting" -> release()
                            "ended", "failed" -> {
                                release()
                                report(onState, next)
                                break
                            }
                            else -> error("Invalid call state")
                        }
                        state = next
                        report(onState, next)
                    }
                    if (state == "connected" && !closed.get()) {
                        reason = "Couldn’t play call audio. Check your audio output."
                        val incoming = CallPcm.decode(result.optString("audio", ""))
                        synchronized(lock) {
                            if (!closed.get()) {
                                if (audio == null && incoming != null) audio = CallAudio(context)
                                audio?.play(incoming)
                            }
                        }
                        reason = "Couldn’t display call video."
                        if(result.optBoolean("videoQueueFull"))video?.requestKeyframe(dropped=true)
                        else if(!justConnected && result.optBoolean("needKeyframe"))video?.refreshPicture()
                        if(video!=null && result.has("retransmitted")){
                            val drops=result.optLong("sinkDrops")
                            video.feedback(result.optLong("retransmitted"),drops>previousDrops)
                            previousDrops=drops
                        }
                        val encoded = (result.opt("video") as? String).orEmpty()
                        if (encoded.isNotEmpty()) video?.consume(encoded, result.optInt("rotation", 0),
                            result.optBoolean("keyframe"))
                    }
                    val remaining=(20L-(SystemClock.elapsedRealtime()-tick)).coerceAtLeast(1L)
                    if(video!=null && state=="connected")video.awaitFrame(remaining)
                    else delay(remaining)
                }
            } catch (_: Exception) {
                // SocketStopped is a CancellationException too. Only suppress it
                // when our own session was disposed.
                currentCoroutineContext().ensureActive()
                release()
                report(failure, reason)
            } finally {
                release()
                closed.set(true)
            }
        }
    }
}
