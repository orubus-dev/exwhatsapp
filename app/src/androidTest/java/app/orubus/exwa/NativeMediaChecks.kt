package app.orubus.exwa

import android.util.Base64
import app.orubus.exwa.call.CallPcm
import app.orubus.exwa.call.CallPlayout

/** Pure fixtures. Never opens a camera, mic, output device or connection. */
internal fun checkNativeMedia() {
    val samples = CallPcm.SAMPLES
    check(samples == 960)
    val pcm = CallPcm()
    val source = ShortArray(samples) { (it * 93 - 32768).toShort() }
    check(pcm.capture { data, _, _ -> data.fill(72); 560 } == null)
    pcm.reset() // mute followed by unmute must discard any pre-mute partial frame
    check(pcm.capture { _, offset, left -> check(offset == 0 && left == samples); 0 } == null)
    var encoded: String? = null
    for (block in 0..2) {
        encoded = pcm.capture { data, offset, left ->
            check(offset == block * 320 && left == samples - offset)
            source.copyInto(data, offset, offset, offset + 320)
            320
        }
        check((encoded == null) == (block < 2))
    }
    val packet = checkNotNull(encoded)
    check(packet.length == 2560 && !packet.contains('\n'))
    check(checkNotNull(CallPcm.decode(packet)).contentEquals(source))
    val bytes = Base64.decode(packet, Base64.NO_WRAP)
    check(bytes.size == 1920 && bytes[0] == 0.toByte() && bytes[1] == 0x80.toByte())
    check(CallPcm.decode(Base64.encodeToString(bytes.copyOf(640), Base64.NO_WRAP))?.size == 320)
    check(CallPcm.decode(Base64.encodeToString(bytes.copyOf(1280), Base64.NO_WRAP))?.size == 640)
    check(CallPcm.decode(packet.drop(4)) == null && CallPcm.decode(packet + "AAAA") == null)
    check(CallPcm.decode("?".repeat(packet.length)) == null)
    check(runCatching { pcm.capture { _, _, _ -> -6 } }.isFailure)

    val output = CallPlayout()
    val played = mutableListOf<Short>()
    output.pump(source) { data, offset, _ ->
        played.addAll(data.take(170))
        check(offset == 0)
        170
    }
    output.pump(null) { _, _, _ -> 0 }
    output.pump(null) { data, offset, length ->
        played.addAll(data.drop(offset))
        length
    }
    check(played.toShortArray().contentEquals(source))
    repeat(6) { frame -> output.pump(ShortArray(samples) { frame.toShort() }) { _, _, _ -> 0 } }
    val order = mutableListOf<Int>()
    output.pump(null) { data, offset, length ->
        check(offset == 0 && length == samples)
        order.add(data[0].toInt())
        length
    }
    check(order == listOf(3, 4, 5))
}
