package app.orubus.exwa.ui.screens

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Normalize an Android Ogg/Opus stream before upload. No re-encoding.
 * Use separate identification and comment pages and a final EOS page.
 * Derive time from the actual packets, independent of UI scheduling. */
internal object OpusNote {
    data class Clip(val data: ByteArray, val seconds: Int)
    private fun crc(bytes:ByteArray):Int {
        var c = 0
        for (b in bytes) {
            c = c xor (b.toInt() shl 24)
            repeat(8) { c = (c shl 1) xor (if(c < 0) 0x04c11db7 else 0) }
        }
        return c
    }
    private fun buffer(n:Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    internal fun page(packet:ByteArray, serial:Int, sequence:Int, position:Long, flags:Int):ByteArray {
        val count=packet.size/255+1
        require(count<=255)
        val b=buffer(27+count+packet.size)
        b.put("OggS".toByteArray()).put(0).put(flags.toByte()).putLong(position)
            .putInt(serial).putInt(sequence).putInt(0).put(count.toByte())
        repeat(count-1) { b.put(255.toByte()) }
        b.put((packet.size%255).toByte()).put(packet)
        b.putInt(22,crc(b.array()))
        return b.array()
    }
    private fun samples(p:ByteArray):Int {
        require(p.isNotEmpty() && p.size<=8192)
        val toc = p[0].toInt() and 255
        val cfg=toc shr 3
        val frame=when {
            cfg>=16 -> 120 shl (cfg and 3)
            cfg>=12 -> 480 shl (cfg and 1)
            else -> intArrayOf(480,960,1920,2880)[cfg and 3]
        }
        val count=when (toc and 3) {
            0 -> 1
            3 -> {require(p.size>=2); p[1].toInt() and 63}
            else -> 2
        }
        return (frame*count).also {require(it in 120..5760)}
    }
    fun normalize(raw:ByteArray):Clip {
        require(raw.size in 64..3_145_728)
        val input=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val out=ByteArrayOutputStream()
        val packet=ByteArrayOutputStream()
        var serial=0
        var seq=0
        var index=0
        var skip=0
        var end=0L
        var finalGranule=0L
        var last=0
        var pending:ByteArray?=null
        while(input.hasRemaining()) {
            val start=input.position()
            require(input.remaining()>=27 && input.int==0x5367674f && input.get().toInt()==0)
            val flags=input.get().toInt()
            require((flags and 1!=0)==(packet.size()>0))
            finalGranule=input.long
            val id=input.int
            if(seq==0) {serial=id;require(flags and 2!=0)}
            require(id==serial && input.int==seq++)
            val checksum=input.int
            val sizes=ByteArray(input.get().toInt() and 255)
            input.get(sizes)
            val stop=input.position()+sizes.sumOf {it.toInt() and 255}
            require(stop<=raw.size && (flags and 4==0 || stop==raw.size))
            val copy=raw.copyOfRange(start,stop)
            copy.fill(0,22,26)
            require(crc(copy)==checksum)
            for (l in sizes) {
                val size=l.toInt() and 255
                packet.write(raw,input.position(),size)
                input.position(input.position()+size)
                require(packet.size()<=65536)
                if(size==255) continue
                val p=packet.toByteArray()
                packet.reset()
                when(index) {
                    0 -> {
                        require(p.size==19 && String(p,0,8)=="OpusHead" && p[8].toInt()==1 &&
                            p[9].toInt()==1 && p[18].toInt()==0)
                        skip=(p[10].toInt() and 255)+((p[11].toInt() and 255) shl 8)
                        require(skip<=48000)
                        out.write(page(p,id,0,0,2))
                    }
                    1 -> {
                        require(p.size>=8 && String(p,0,8)=="OpusTags")
                        val tags=buffer(20).put("OpusTags".toByteArray()).putInt(4).put("exwa".toByteArray()).putInt(0)
                        out.write(page(tags.array(),id,1,0,0))
                    }
                    else -> {
                        pending?.let {out.write(page(it,id,index-1,end,0))}
                        last=samples(p)
                        end+=last
                        require(end<=48_000L*301)
                        pending=p
                    }
                }
                index++
            }
        }
        require(packet.size()==0 && end>skip)
        if(finalGranule in (end-last+1)..end && finalGranule>skip) end=finalGranule
        out.write(page(requireNotNull(pending),serial,index-1,end,4))
        require(out.size()<=3_145_728)
        return Clip(out.toByteArray(), ((end-skip+47999)/48000).toInt().coerceIn(1,300))
    }
}
