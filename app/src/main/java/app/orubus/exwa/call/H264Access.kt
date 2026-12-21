package app.orubus.exwa.call

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** H.264 elementary stream framing only. Transport and timestamps belong to the call. */
internal object H264Access {
    const val LIMIT=200*1024
    private val prefix=byteArrayOf(0,0,0,1)
    data class Config(val sps:ByteArray,val pps:ByteArray,val width:Int,val height:Int)
    data class Access(val bytes:ByteArray,val key:Boolean,val brokenChain:Boolean=false)

    // A decoder may conceal a missing reference as blocky pixels and still
    // report success. Wait for an IDR instead. B pictures with nal_ref_idc=0
    // never advance frame_num. Only apply this to progressive, gap-free SPS.
    internal class Continuity {
        private var previous:Int?=null
        fun gap(current:Int,bits:Int,key:Boolean):Boolean{
            val prior=previous
            previous=current
            return !key && prior!=null && current!=((prior+1) and ((1 shl bits)-1))
        }
    }

    private fun type(bytes:ByteArray)=bytes[0].toInt() and 31
    private fun units(bytes:ByteArray):List<ByteArray>{
        require(bytes.size in 4..LIMIT)
        val out=ArrayList<ByteArray>()
        fun add(a:Int,b:Int){
            require(out.size<128 && b>a && bytes[a].toInt() and 128==0)
            out.add(bytes.copyOfRange(a,b))
        }
        fun prefixAt(i:Int):Int{
            if(i+2>=bytes.size || bytes[i]!=0.toByte() || bytes[i+1]!=0.toByte())return 0
            return when{
                bytes[i+2]==1.toByte()->3
                bytes[i+2]==0.toByte() && i+3<bytes.size && bytes[i+3]==1.toByte()->4
                else->0
            }
        }
        if(prefixAt(0)>0){
            var i=0
            while(i<bytes.size){
                val start=i+prefixAt(i)
                i=start
                while(i<bytes.size && prefixAt(i)==0)i++
                add(start,i)
            }
        }else{
            // Some vendor encoders return four-byte length prefixes.
            val data=ByteBuffer.wrap(bytes)
            while(data.hasRemaining()){
                require(data.remaining()>=4)
                val length=data.int
                require(length in 1..data.remaining())
                add(data.position(),data.position()+length)
                data.position(data.position()+length)
            }
        }
        return out
    }

    /** Keep parameter sets across config-only buffers. Include fresh copies
     * on every outbound IDR to allow joining, packet loss and camera flips. */
    class Stream(private val localEncoder:Boolean=false){
        private var sps:ByteArray?=null
        private var pps:ByteArray?=null
        private var frameBits=0
        private val chain=Continuity()
        fun config():Config?{
            val sequence=sps?:return null
            val picture=pps?:return null
            val (width,height)=dimensions(sequence,localEncoder)
            return Config(prefix+sequence,prefix+picture,width,height)
        }
        fun read(bytes:ByteArray):Access?{
            val parts=units(bytes)
            for(part in parts)when(type(part)){
                7->{require(part.size in 4..4096);sps=part}
                8->{require(part.size in 2..4096);pps=part}
            }
            if(parts.none{type(it) in 1..5})return null
            val key=parts.any{type(it)==5}
            val data=ByteArrayOutputStream(bytes.size)
            fun append(nal:ByteArray){
                require(data.size()+4+nal.size<=LIMIT)
                data.write(prefix);data.write(nal)
            }
            if(key){
                append(sps?:return null)
                append(pps?:return null)
            }
            parts.filterNot{type(it)==7 || type(it)==8}.forEach(::append)
            if(key)frameBits=dimensions(requireNotNull(sps),localEncoder).third
            val picture=parts.firstOrNull{type(it) in listOf(1,5) && (it[0].toInt() and 0x60)!=0}
            val lost=if(frameBits!=0 && picture!=null){
                val header=Bits(picture.copyOf(minOf(picture.size,64)))
                header.ue();header.ue();header.ue()
                chain.gap(header.take(frameBits),frameBits,key)
            }else false
            return Access(data.toByteArray(),key,lost)
        }
    }

    // Decode just the sequence header. Bound all loops and dimensions before
    // allocating an Android decoder for a remote stream.
    private class Bits(bytes:ByteArray){
        val data=ByteArray(bytes.size)
        var length=0
        var position=0
        init{
            var zeros=0
            for(i in 1 until bytes.size){
                val b=bytes[i]
                if(zeros>=2 && b==3.toByte()){zeros=0;continue}
                data[length++]=b
                zeros=if(b==0.toByte())zeros+1 else 0
            }
        }
        fun take(n:Int):Int{
            require(position+n<=length*8)
            var value=0
            repeat(n){
                val bit=data[position/8].toInt() shr (7-position%8)
                value=value*2+(bit and 1)
                position++
            }
            return value
        }
        fun ue():Int{
            var zeros=0
            while(take(1)==0){zeros++;require(zeros<=15)}
            return (1 shl zeros)-1+take(zeros)
        }
        fun se():Int{
            val n=ue()
            return if(n%2==0)-n/2 else (n+1)/2
        }
    }
    private fun dimensions(sps:ByteArray,localEncoder:Boolean):Triple<Int,Int,Int> = with(Bits(sps)){
        val profile=take(8)
        take(16);ue()
        if(profile in listOf(100,110,122,244,44,83,86,118,128,138,139,134,135)){
            require(ue()==1 && ue()==0 && ue()==0) // 8-bit YUV 4:2:0
            take(1)
            if(take(1)==1)repeat(8){index->
                if(take(1)==1){
                    var last=8
                    var next=8
                    repeat(if(index<6)16 else 64){
                        if(next!=0)next=(last+se()+256) and 255
                        if(next!=0)last=next
                    }
                }
            }
        }
        val frameBits=ue()+4
        require(frameBits in 4..16)
        when(ue()){
            0->ue()
            1->{take(1);se();se();val refs=ue();require(refs<=255);repeat(refs){se()}}
            2->Unit
            else->error("Unsupported picture order")
        }
        ue()
        val gaps=take(1)
        val width=(ue()+1)*16
        val rows=ue()+1
        val progressive=take(1)
        val height=rows*16*(2-progressive)
        // Only the device encoder may opt in to 4K. Keep the existing
        // decoder budget for untrusted remote parameter sets.
        val side=if(localEncoder)3840 else 1920
        val area=if(localEncoder)3840L*2160 else 1920L*1088
        require(width in 16..side && height in 16..side && width.toLong()*height<=area)
        Triple(width,height,if(gaps==0 && progressive==1)frameBits else 0)
    }
}
