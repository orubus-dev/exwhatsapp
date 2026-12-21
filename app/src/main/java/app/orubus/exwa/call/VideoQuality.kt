package app.orubus.exwa.call

/** Upper bound on outgoing camera capture, never a promise about incoming video. */
internal enum class CameraQuality(val label:String,val width:Int,val height:Int) {
    SD("Data saver",640,480), HD("HD",1280,720), FULL("Full HD",1920,1080),
    SMOOTH("Smooth HD",1280,720), CAPTURE4K("4K capture",1280,720);

    // Native calls negotiate AVC without a confirmed UHD decoder at the far end.
    // Use the higher resolution for the camera texture only.
    fun oversample(w:Int,h:Int)=this==CAPTURE4K && w==3840 && h==2160

    val fallback get()=when(this){
        SMOOTH, CAPTURE4K -> HD
        FULL -> HD
        HD,SD -> SD
    }
    val motion get()=this==SMOOTH || this==FULL
    val fps get()=if(motion)30 else 20

    fun supports(w:Int,h:Int)=w in 320..width && h in 240..height

    companion object {
        const val key="callVideoQuality"
        fun selected(raw:String)=if(raw=="UHD")FULL else values().firstOrNull{it.name==raw} ?: HD
    }
}

/**
 * Feedback is coarse: a missing NACK is not a bandwidth estimate. Probe
 * upward slowly, back off quickly and let audio win on constrained links.
 * Counters are sampled once per second and reset with the camera stream.
 */
internal class VideoQuality(private val pixels:Int,private val smooth:Boolean=false,initialRate:Int?=null) {
    private val ceiling=when{
        pixels>1280*720->3_000_000
        pixels>=900000->1_800_000
        pixels>=500000->1_300_000
        else->900_000
    }
    private val startingRate=when{
        smooth && pixels>1280*720 -> 2_000_000
        smooth -> 1_200_000
        else -> 840_000
    }
    var rate=minOf(initialRate ?: startingRate,ceiling)
        private set
    val framePeriodNs get()=when{
        // Smooth spends fewer bits on each frame before giving up motion.
        smooth && rate>=820_000 -> 33_333_333L
        smooth && rate>=480_000 -> 41_666_667L
        smooth -> 50_000_000L
        rate<480_000->91_000_000L
        rate<820_000->60_000_000L
        else->50_000_000L
    }
    private var steady=0
    private var previous=0L
    private var pressure=0
    private var lowSamples=0
    val reduceResolution get()=smooth && pixels>=900000 && lowSamples>=3
    private var sampled=false
    fun congested(){pressure++}
    fun update(retransmits:Long):Int{
        val delta=if(sampled)(retransmits-previous).coerceAtLeast(0) else 0L
        previous=retransmits
        sampled=true
        when{
            // Brief encoder bursts are local scheduling noise. Only sustained
            // saturation or transport loss should cost a resolution tier.
            pressure>=(if(smooth)4 else 2) || delta>=5->{
                rate=maxOf(320_000,rate*7/10)
                steady=0
            }
            pressure>(if(smooth)1 else 0) || delta>0->steady=0
            ++steady>=3->{
                steady=0
                rate=minOf(ceiling,rate+160_000)
            }
        }
        val threshold=if(pixels>1280*720)1_400_000 else 650_000
        lowSamples=if(rate<threshold)lowSamples+1 else 0
        pressure=0
        return rate
    }
}

/** Owned by the camera worker. Count only frames ready for the media pump.
 * Camera2 can stop producing buffers without a disconnect callback. */
internal class CameraProgress(startMs:Long) {
    enum class Action { NONE, SYNC, REOPEN }
    private var lastFrame=startMs
    private var requested=false
    private var healthySince=startMs
    fun emitted(now:Long):Boolean {
        if(now-lastFrame>=800)healthySince=now
        lastFrame=now
        requested=false
        return now-healthySince>=3000
    }
    fun check(now:Long):Action {
        val elapsed=now-lastFrame
        if(elapsed>=2000)return Action.REOPEN
        if(elapsed<800 || requested)return Action.NONE
        requested=true
        return Action.SYNC
    }
}
