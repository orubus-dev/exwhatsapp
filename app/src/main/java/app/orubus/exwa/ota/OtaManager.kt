package app.orubus.exwa.ota

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import app.orubus.exwa.BuildConfig
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

object OtaManager {
    private const val FEED = "https://exwa.pages.dev/ota/latest.json"
    private const val RELEASES = "https://github.com/orubus-dev/exwhatsapp/releases/download"
    private val client = OkHttpClient.Builder().followSslRedirects(false).build()
    private val downloads = Mutex()
    private val editions = mapOf("app.orubus.exwa" to "exwa", "app.orubus.whatsapp" to "exwa2")

    data class Manifest(
        val version: String, val code: Long, val url: String, val sha256: String,
        val notes: String, val size: Long
    )

    fun supported(packageName: String) = packageName in editions

    // The original top-level fields remain compatible with the first edition.
    internal fun parse(json: JSONObject, pkg: String, installed: Long): Manifest? {
        val name = requireNotNull(editions[pkg])
        val code = json.getLong("code")
        require(code > 0)
        if (code <= installed) return null
        val version = json.getString("version")
        require(version.matches(Regex("[0-9]+(?:[.][0-9]+){1,4}")))
        val entry = if (name == "exwa") json else json.getJSONObject("packages").getJSONObject(pkg)
        val url = entry.getString("url")
        require(url == "$RELEASES/v$version/$name-$version.apk")
        val hash = entry.getString("sha256").lowercase()
        require(hash.matches(Regex("[0-9a-f]{64}")))
        val size = entry.getLong("sizeBytes")
        require(size > 0)
        return Manifest(version, code, url, hash, json.optString("notes"), size)
    }

    suspend fun check(ctx: Context): Manifest? = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(FEED).build()).execute().use { response ->
            check(response.isSuccessful)
            parse(JSONObject(requireNotNull(response.body).string()), ctx.packageName, BuildConfig.VERSION_CODE.toLong())
        }
    }

    internal suspend fun copyVerified(input: InputStream, output: OutputStream, manifest: Manifest) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            check(total <= manifest.size)
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
        check(total == manifest.size)
        check(digest.digest().joinToString("") { "%02x".format(it) } == manifest.sha256)
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28)
        signingInfo?.apkContentsSigners.orEmpty().toSet() else signatures.orEmpty().toSet()

    @Suppress("DEPRECATION")
    private fun validatePackage(ctx: Context, apk: File, manifest: Manifest) {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val archive = requireNotNull(ctx.packageManager.getPackageArchiveInfo(apk.path, flags))
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, flags)
        check(archive.packageName == ctx.packageName && archive.versionName == manifest.version)
        val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        check(code == manifest.code && code > BuildConfig.VERSION_CODE)
        check(installed.signers().isNotEmpty() && installed.signers() == archive.signers())
    }

    // Deliver a read-only installer URI only after the full file has been verified.
    suspend fun prepare(ctx: Context, manifest: Manifest): Intent = withContext(Dispatchers.IO) {
        downloads.withLock {
            val pkg = ctx.packageName
            val edition = requireNotNull(editions[pkg])
            check(manifest.url == "$RELEASES/v${manifest.version}/$edition-${manifest.version}.apk")
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val staged = File.createTempFile("pending-", ".apk", dir)
            try {
                client.newCall(Request.Builder().url(manifest.url).build()).execute().use { response ->
                    check(response.isSuccessful)
                    val body = requireNotNull(response.body)
                    check(body.contentLength() < 0 || body.contentLength() == manifest.size)
                    staged.outputStream().use { copyVerified(body.byteStream(), it, manifest) }
                }
                currentCoroutineContext().ensureActive()
                validatePackage(ctx, staged, manifest)
                val apk = File(dir, "update-${manifest.code}.apk")
                check(staged.renameTo(apk))
                dir.listFiles()?.filter { it != apk && it.name.startsWith("update-") }?.forEach { it.delete() }
                val uri = FileProvider.getUriForFile(ctx, "$pkg.fileprovider", apk)
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } finally {
                staged.delete()
            }
        }
    }
}
