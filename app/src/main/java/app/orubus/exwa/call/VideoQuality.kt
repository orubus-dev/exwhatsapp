package app.orubus.exwa.call

/**
 * Feedback is coarse: a missing NACK is not a bandwidth estimate. Probe
 * upward slowly, back off quickly and let audio win on constrained links.
 * Counters are sampled once per second and reset with the camera stream.
 */
internal class VideoQuality(private val pixels:Int) {
    private val ceiling=when{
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
