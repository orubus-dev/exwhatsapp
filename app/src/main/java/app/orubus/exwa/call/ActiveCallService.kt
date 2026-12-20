package app.orubus.exwa.call

import android.app.*
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.orubus.exwa.Accounts
import app.orubus.exwa.R
import app.orubus.exwa.engine.CrashNet

// The peer belongs to the singleTask account activity. Never restart capture after process death.
// All session mutations and service callbacks run on that account's main thread.
open class ActiveCallService : Service() {
    companion object {
        private const val CHANNEL = "exwa_ongoing_calls"
        private var current: String? = null
        private var active: String? = null
        private var hangup: (() -> Unit)? = null
        private fun service(context: Context) = Intent(context, when (Accounts.slot) {
            2 -> ActiveCallService2::class.java
            3 -> ActiveCallService3::class.java
            else -> ActiveCallService::class.java
        })
        fun ready(id: String) = id == active && id == current
        fun start(context: Context, id: String, end: () -> Unit): Boolean {
            if (current != null || ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return false
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return false
            current = id
            hangup = end
            return try {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Ongoing calls",
                    NotificationManager.IMPORTANCE_LOW))
                check(manager.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE)
                checkNotNull(ContextCompat.startForegroundService(context, service(context).setAction(id)))
                true
            } catch (e: RuntimeException) {
                current = null
                hangup = null
                CrashNet.recordFailure("Call foreground start", e)
                false
            }
        }
        fun finish(context: Context, id: String) {
            if (id != current) return
            current = null
            hangup = null
            active = null
            context.stopService(service(context))
        }
    }

    private var owned: String? = null
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = current
        if (id == null) {
            stopSelf(startId)
        } else if (intent?.action == "end.$id") {
            hangup?.invoke()
        } else if (intent?.action == id) {
            val key = 840 + Accounts.slot
            try {
                val open = PendingIntent.getActivity(this, key, Intent(this, Accounts.activity())
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
                val end = PendingIntent.getService(this, key, service(this).setAction("end.$id"),
                    PendingIntent.FLAG_IMMUTABLE)
                val notice = Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_exwa_chat).setOngoing(true).setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_CALL)
                    .setContentTitle("EXWA call").setContentText("Tap to return to your call")
                    .setContentIntent(open)
                    .addAction(Notification.Action.Builder(null, "End call", end).build())
                    .build()
                startForeground(key, notice)
                active = id
                owned = id
            } catch (e: RuntimeException) {
                CrashNet.recordFailure("Call notification", e)
                finish(this, id)
            }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        if (owned != null && owned == current) {
            active = null
            hangup?.invoke()
        }
        super.onDestroy()
    }
}
class ActiveCallService2 : ActiveCallService()
class ActiveCallService3 : ActiveCallService()
