package app.orubus.exwa.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boots the ex engine after device restart so the session
 * keeps running without opening the app.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            // Android 15 can restrict dataSync FGS from boot; the engine
            // also self-starts when the app is opened, so this is best-effort.
            runCatching { ExEngineService.start(context) }
        }
    }
}
