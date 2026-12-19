package app.orubus.exwa

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.orubus.exwa.engine.ExEngineService
import app.orubus.exwa.notify.NotificationEngine
import app.orubus.exwa.ota.OtaManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache

class ExwaApp : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        Accounts.init(this)
        // FIRST — before anything in this process can die unseen
        app.orubus.exwa.engine.CrashNet.install(this)
        // socket bus: every process registers so the UI can find the engine
        // through the port file (the engine runs in its own :engine process)
        app.orubus.exwa.data.CoreBus.init(this)
        if (BuildConfig.DEBUG) app.orubus.exwa.engine.PairRelay.configureDebugRelay(this)
        OtaManager.init(this)
        createChannels()
        // exwa images / exwa documents / exwa videos — created on first start,
        // recreated silently if the user cleared storage.
        // OFF the main thread: mkdirs on a sick storage stack is exactly the
        // wedge that froze every launch on the splash screen. Application
        // onCreate must never touch disk — the first frame draws regardless.
        Thread {
            runCatching { app.orubus.exwa.data.MediaDirs.ensure(this) }
            runCatching {
                val old=System.currentTimeMillis()-86400000L
                cacheDir.resolve(Accounts.scoped("playback")).listFiles()?.filter{it.lastModified()<old}?.forEach{it.delete()}
            }
        }.start()
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                ExEngineService.CH_ENGINE,
                "exwa engine",
                NotificationManager.IMPORTANCE_MIN
            ).apply { description = "Keeps exwa linked and running on-device" }
        )
        nm.createNotificationChannel(NotificationChannel("calls","Incoming calls",NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("statuses","Status updates",NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(
            NotificationChannel(
                "messages",
                "Messages",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        nm.createNotificationChannel(
            NotificationChannel(
                NotificationEngine.CH_SYSTEM,
                "exwa system",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Linking codes and account status" }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                "ota",
                "App updates",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve(Accounts.scoped("image_cache")))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()
}
