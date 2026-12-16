package app.orubus.exwa.engine

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the CPU awake for the whole linking window.
 *
 * When the user leaves exwa to type the pairing code into WhatsApp, Android
 * would happily freeze the engine mid-handshake — the primary phone then
 * times out with "something went wrong". A partial wake lock for the 2
 * minutes that matter removes that failure mode; it releases on
 * linked/failed or after a hard 10-minute cap.
 */
object PairGuard {

    private const val TAG = "exwa:pair"
    private const val MAX_MS = 10 * 60 * 1000L

    @Volatile
    private var lock: PowerManager.WakeLock? = null

    fun begin(ctx: Context) {
        if (lock?.isHeld == true) return
        runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
            wl.setReferenceCounted(false)
            wl.acquire(MAX_MS)
            lock = wl
        }
    }

    fun end() {
        runCatching { lock?.release() }
        lock = null
    }
}
