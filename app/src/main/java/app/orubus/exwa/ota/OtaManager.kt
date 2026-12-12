package app.orubus.exwa.ota

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Over-the-air updates, self-hosted on exwas.pages.dev.
 * Flow: check manifest -> download APK -> verify SHA-256 ->
 * PackageInstaller session -> prompt user.
 */
object OtaManager {

    const val OTA_URL = "https://exwas.pages.dev/ota/latest.json"

    private val client = OkHttpClient.Builder().build()

    @Volatile
    private var appCtx: Context? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    data class Manifest(
        val version: String,
        val code: Long,
        val url: String,
        val sha256: String,
        val notes: String
    )

    fun currentVersion(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0.0"
    }.getOrDefault("0.0.0")

    private fun currentCode(): Long {
        val ctx = appCtx ?: return 1L
        return runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
        }.getOrDefault(1L)
    }

    /** Returns a manifest when an update is available, null when current. */
    suspend fun check(): Manifest? = withContext(Dispatchers.IO) {
        runCatching {
            val resp = client.newCall(Request.Builder().url(OTA_URL).build()).execute()
            resp.use {
                val body = it.body ?: return@runCatching null
                val json = JSONObject(body.string())
                val m = Manifest(
                    version = json.getString("version"),
                    code = json.getLong("code"),
                    url = json.getString("url"),
                    sha256 = json.optString("sha256"),
                    notes = json.optString("notes")
                )
                if (m.code > currentCode()) m else null
            }
        }.getOrNull()
    }

    /** Download, verify and hand to the system installer. */
    suspend fun installLatest(ctx: Context, manifest: Manifest) {
        withContext(Dispatchers.IO) {
            val apk = File(ctx.cacheDir, "exwa-update-${manifest.version}.apk")
            val req = Request.Builder().url(manifest.url).build()
            client.newCall(req).execute().use { resp ->
                val sink = apk.outputStream()
                resp.body!!.byteStream().copyTo(sink)
                sink.close()
            }

            if (manifest.sha256.isNotBlank()) {
                val digest = MessageDigest.getInstance("SHA-256").digest(apk.readBytes())
                val hex = digest.joinToString("") { "%02x".format(it) }
                check(hex.equals(manifest.sha256, ignoreCase = true)) { "OTA checksum mismatch" }
            }

            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            )
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)

            session.openWrite("exwa.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }

            val confirm = Intent(ctx, InstallReceiver::class.java)
                .setAction("app.orubus.exwa.OTA_CONFIRM")
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            val pi = PendingIntent.getBroadcast(
                ctx, sessionId, confirm,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            session.commit(pi.intentSender)
            session.close()
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // install status delivered; the system shows the confirmation UI
    }
}
