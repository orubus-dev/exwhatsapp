package app.orubus.exwa.engine

import app.orubus.exwa.Accounts

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * exwa crash net — the app must never die silently again.
 *
 * What went wrong before: after a storage wipe the phone's disk layer went
 * sick, startup I/O wedged the main thread before the first frame and every
 * version of exwa died the same death — "app not responding" on the loading
 * screen, then "app keeps closing", forever, on every install. Nobody could
 * see WHY because ANRs leave no log the user can reach.
 *
 * CrashNet makes the invisible visible:
 *  - every uncaught crash is appended to a small on-device log;
 *  - a watchdog thread probes the main thread — if it does not answer for
 *    5s the watchdog dumps the main thread's stack into the same log, which
 *    is exactly the ANR evidence that Android never shows the user;
 *  - it counts back-to-back broken launches: two in a row and the next
 *    start opens in SAFE MODE — a plain, glass-free recovery screen with a
 *    copy-report button and a non-destructive refresh;
 *  - the streak clears the moment the main thread proves responsive.
 *
 * Everything is bounded (log file capped, stack depth capped, wakeups rare)
 * so the net itself can never become the hang.
 */
object CrashNet {

    private const val FILE = "crashnet.log"
    private const val MAX_BYTES = 96 * 1024
    private const val PREFS = "exwa_crashnet"
    private const val KEY_STREAK = "streak"
    private const val SAFE_MODE_STREAK = 2
    private const val KEY_EXIT = "last_exit"

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var streakPrefs: android.content.SharedPreferences? = null

    /** Two or more launches in a row died before the main thread answered. */
    @Volatile
    var safeMode: Boolean = false
        private set

    private val lock = Any()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun install(ctx: Context) {
        if (appCtx != null) return
        appCtx = ctx.applicationContext
        logFile = File(Accounts.files(ctx), FILE)
        // The UI and service can start within milliseconds of each other.
        // A recent heartbeat is not evidence that either process crashed.
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
            else runCatching {
                ctx.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
                    .first { it.pid == android.os.Process.myPid() }.processName
            }.getOrDefault(ctx.packageName)
        val prefsName = Accounts.scoped(if (process.contains(":engine")) PREFS + "_engine" else PREFS)
        streakPrefs = ctx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 30) runCatching {
            val last = ctx.getSystemService(android.app.ActivityManager::class.java)
                .getHistoricalProcessExitReasons(ctx.packageName, 0, 8)
                .firstOrNull { it.processName == process } ?: return@runCatching
            val prefs = streakPrefs ?: return@runCatching
            if (last.timestamp > prefs.getLong(KEY_EXIT, 0)) {
                prefs.edit().putLong(KEY_EXIT, last.timestamp).apply()
                // Java failures are already counted by the handler below.
                when (last.reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
                    android.app.ApplicationExitInfo.REASON_ANR -> bumpStreak()
                    android.app.ApplicationExitInfo.REASON_CRASH -> Unit
                    else -> markAlive()
                }
            }
        }

        // streak from the previous run(s) — did we already die back-to-back?
        val streak = runCatching { streakPrefs?.getInt(KEY_STREAK, 0) ?: 0 }.getOrDefault(0)
        safeMode = streak >= SAFE_MODE_STREAK
        if (safeMode) log("SAFE MODE armed — $streak broken launches in a row")

        // ---- crash hook: every uncaught death lands in the log ------------
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                recordFailure("FATAL on ${t.name}", e)
                bumpStreak()
            }
            previous?.uncaughtException(t, e)
        }

        // ---- main-thread watchdog -----------------------------------------
        healthySince = android.os.SystemClock.elapsedRealtime()
        val main = Handler(Looper.getMainLooper())
        thread(name = "exwa-watchdog", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            while (true) {
                val answered = AtomicBoolean(false)
                runCatching { main.post { answered.set(true) } }
                Thread.sleep(5_000)
                if (!answered.get()) {
                    // main thread wedged ≥5s — dump WHERE, then back off
                    runCatching {
                        log("WATCHDOG: main thread unresponsive for >=5s")
                        Looper.getMainLooper().thread.stackTrace
                            .take(50)
                            .forEach { log("  at $it") }
                    }
                    Thread.sleep(20_000)
                } else {
                    val current = runCatching { streakPrefs?.getInt(KEY_STREAK, 0) ?: 0 }.getOrDefault(0)
                    if (!safeMode && current > 0 && android.os.SystemClock.elapsedRealtime()-healthySince >= 30_000) markAlive()
                }
            }
        }
    }

    /** Called once the main thread is proven responsive — clears the streak. */
    fun markAlive() {
        runCatching {
            streakPrefs?.edit()?.putInt(KEY_STREAK, 0)?.apply()
        }
    }

    private fun bumpStreak() {
        runCatching {
            val sp = streakPrefs ?: return
            val next = (sp.getInt(KEY_STREAK, 0) + 1).coerceAtMost(10)
            // commit, not apply — we may be dying this instant
            sp.edit().putInt(KEY_STREAK, next).commit()
        }
    }

    /** Append one line, timestamps included, file bounded. Never throws. */
    fun log(msg: String) {
        synchronized(lock) {
            runCatching {
                val f = logFile ?: return
                val line = "${fmt.format(Date())} $msg\n"
                if (f.length() > MAX_BYTES) {
                    // keep the tail — the newest evidence is what matters
                    val bytes = f.readBytes()
                    f.writeBytes(bytes.copyOfRange(bytes.size - MAX_BYTES / 2, bytes.size))
                }
                f.appendText(line)
            }
        }
    }

    /**
     * The human-readable report — recent log tail. Null when nothing ever
     * went wrong, so the UI only shows the reporter when there is news.
     */
    fun report(maxChars: Int = 32000): String? {
        synchronized(lock) {
            return runCatching {
                val f = logFile ?: return null
                if (!f.exists() || f.length() == 0L) return null
                val bytes = f.readBytes()
                val from = maxOf(0, bytes.size - maxChars)
                String(bytes, from, bytes.size - from, Charsets.UTF_8)
                    .trim()
                    .takeIf { it.isNotEmpty() }
            }.getOrNull()
        }
    }

    // Avoid exporting exception messages, which can contain private chat text.
    fun recordFailure(stage:String, failure:Throwable) {
        log(buildString {
            append(stage).append(" · ").append(app.orubus.exwa.BuildConfig.VERSION_NAME)
            append(" · API ").append(android.os.Build.VERSION.SDK_INT)
            generateSequence(failure){it.cause}.take(5).forEach {
                append("\n").append(it.javaClass.name)
                it.stackTrace.take(40).forEach { frame -> append("\n  at ").append(frame) }
            }
        })
    }

    @Volatile private var healthySince=0L

    fun retryStartup() {
        healthySince=android.os.SystemClock.elapsedRealtime()
        // Keep the streak until the watchdog sees a healthy, responsive launch.
        safeMode = false
    }
}
