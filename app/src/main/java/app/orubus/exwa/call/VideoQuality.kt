package app.orubus.exwa.call

/** Upper bound on outgoing camera capture, never a promise about incoming video. */
internal enum class CameraQuality(val label:String,val width:Int,val height:Int) {
    SD("Data saver",640,480), HD("HD",1280,720), FULL("Full HD",1920,1080);

    fun supports(w:Int,h:Int)=w in 320..width && h in 240..height

    companion object {
        const val key="callVideoQuality"
        fun selected(raw:String)=values().firstOrNull{it.name==raw} ?: HD
    }
}

/**
 * Feedback is coarse: a missing NACK is not a bandwidth estimate. Probe
 * upward slowly, back off quickly and let audio win on constrained links.
 * Counters are sampled once per second and reset with the camera stream.
 */
internal class VideoQuality(private val pixels:Int) {
    private val ceiling=when{
        pixels>1280*720->3_000_000
        pixels>=900000->1_800_000
        pixels>=500000->1_300_000
        else->900_000
    }
    var rate=minOf(840_000,ceiling)
        private set
    val framePeriodNs get()=when{
        rate<480_000->91_000_000L
        rate<820_000->60_000_000L
        else->44_000_000L
    }
    private var steady=0
    private var previous=0L
    private var pressure=0
    private var sampled=false
    fun congested(){pressure++}
    fun update(retransmits:Long):Int{
        val delta=if(sampled)(retransmits-previous).coerceAtLeast(0) else 0L
        previous=retransmits
        sampled=true
        when{
            pressure>=2 || delta>=5->{
                rate=maxOf(320_000,rate*7/10)
                steady=0
            }
            pressure>0 || delta>0->steady=0
            ++steady>=3->{
                steady=0
                rate=minOf(ceiling,rate+160_000)
            }
        }
        pressure=0
        return rate
    }
}
