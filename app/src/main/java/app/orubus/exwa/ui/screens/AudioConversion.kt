package app.orubus.exwa.ui.screens

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.AudioFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Decode locally to WAV with a bounded temporary file. */
internal suspend fun writeWave(bytes:ByteArray,file:File) {
    val extractor=MediaExtractor()
    var decoder:MediaCodec?=null
    try {
        extractor.setDataSource(VoiceSource(bytes))
        val track=(0 until extractor.trackCount).first {extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
        extractor.selectTrack(track)
        val format=extractor.getTrackFormat(track)
        val codec=MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        decoder=codec
        codec.configure(format,null,null,0)
        codec.start()
        val info=MediaCodec.BufferInfo()
        RandomAccessFile(file,"rw").use { output ->
            output.setLength(0)
            output.seek(44)
            var eof=false
            var updated=android.os.SystemClock.elapsedRealtime()
            var rate=0
            var channels=0
            while(true) {
                currentCoroutineContext().ensureActive()
                check(android.os.SystemClock.elapsedRealtime()-updated<6000)
                if(!eof){
                    val i=codec.dequeueInputBuffer(5000)
                    if(i>=0){
                        val buf=requireNotNull(codec.getInputBuffer(i))
                        buf.clear()
                        val size=extractor.readSampleData(buf,0)
                        if(size<0) {
                            codec.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eof=true
                        } else {
                            codec.queueInputBuffer(i,0,size,extractor.sampleTime,0)
                            extractor.advance()
                        }
                    }
                }
                val slot=codec.dequeueOutputBuffer(info,5000)
                if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val actual=codec.outputFormat
                    rate=actual.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels=actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    require(rate in 8000..192000 && channels in 1..2)
                    require(!actual.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                        actual.getInteger(MediaFormat.KEY_PCM_ENCODING)==AudioFormat.ENCODING_PCM_16BIT)
                } else if(slot>=0) {
                    updated=android.os.SystemClock.elapsedRealtime()
                    if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                        require(output.length()+info.size<=64L*1024*1024)
                        val buf=requireNotNull(codec.getOutputBuffer(slot))
                        buf.position(info.offset)
                        buf.limit(info.offset+info.size)
                        val piece=ByteArray(info.size)
                        buf.get(piece)
                        output.write(piece)
                    }
                    codec.releaseOutputBuffer(slot,false)
                    if(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) break
                }
            }
            val length=output.length().toInt()-44
            require(length>0 && channels>0 && length%(channels*2)==0)
            val header=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36+length).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate*channels*2)
                .putShort((channels*2).toShort()).putShort(16).put("data".toByteArray()).putInt(length)
            output.seek(0)
            output.write(header.array())
        }
    } finally {decoder?.release();extractor.release()}
}
