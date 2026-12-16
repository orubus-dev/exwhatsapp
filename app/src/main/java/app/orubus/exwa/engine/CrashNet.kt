package app.orubus.exwa.engine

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
 *    copy-report button and a one-tap full reset;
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
    private const val HEARTBEAT = "crashnet_alive"
    private const val HEARTBEAT_MAX_AGE_MS = 60_000L
    private const val HEARTBEAT_WRITE_EVERY_MS = 30_000L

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
        logFile = File(ctx.filesDir, FILE)
        streakPrefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // ---- unclean-death detection ----------------------------------
        // A native signal (SIGSEGV/SIGABRT in the GPU stack or the core)
        // never reaches the Java exception handler — the process just dies
        // and the dialog loops forever with nothing logged. The heartbeat
        // file catches it: if the previous process was alive seconds before
        // this launch and is now gone, it died uncleanly.
        runCatching {
            val beat = File(ctx.filesDir, HEARTBEAT)
            if (beat.exists()) {
                val age = System.currentTimeMillis() - beat.lastModified()
                if (age < HEARTBEAT_MAX_AGE_MS) {
                    log("UNCLEAN DEATH — previous process died ${age / 1000}s after its last " +
                        "heartbeat (native signal or hard kill)")
                    bumpStreak()
                }
            }
            // fresh heartbeat for this run
            beat.setLastModified(System.currentTimeMillis())
            if (!beat.exists()) beat.writeText("")
        }

        // streak from the previous run(s) — did we already die back-to-back?
        val streak = runCatching { streakPrefs?.getInt(KEY_STREAK, 0) ?: 0 }.getOrDefault(0)
        safeMode = streak >= SAFE_MODE_STREAK
        if (safeMode) log("SAFE MODE armed — $streak broken launches in a row")

        // ---- crash hook: every uncaught death lands in the log ------------
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                log("FATAL on ${t.name}: ${e.javaClass.name}: ${e.message ?: "-"}")
                e.stackTrace.take(40).forEach { log("  at $it") }
                bumpStreak()
            }
            previous?.uncaughtException(t, e)
        }

        // ---- main-thread watchdog -----------------------------------------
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
                    // main is alive — a healthy launch happened at some point;
                    // refresh the heartbeat (throttled) and clear the streak
                    runCatching {
                        val beat = File(appCtx?.filesDir ?: return@runCatching, HEARTBEAT)
                        val now = System.currentTimeMillis()
                        if (!beat.exists() || now - beat.lastModified() > HEARTBEAT_WRITE_EVERY_MS) {
                            beat.setLastModified(now)
                            if (!beat.exists()) beat.writeText("")
                        }
                    }
                    val current = runCatching { streakPrefs?.getInt(KEY_STREAK, 0) ?: 0 }.getOrDefault(0)
                    if (current > 0) markAlive()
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
            val sp = appCtx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return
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
    fun report(maxChars: Int = 1500): String? {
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

    /** Full reset — clears every volatile piece of exwa state on-disk. */
    fun resetAll(ctx: Context): List<String> {
        val wiped = mutableListOf<String>()
        fun kill(f: File?) {
            runCatching {
                if (f == null) return
                if (f.isDirectory) f.listFiles()?.forEach { kill(it) }
                if (f.exists() && f.delete()) wiped.add(f.name)
            }
        }
        val files = ctx.filesDir
        kill(File(files, "datastore"))                 // DataStore prefs
        kill(File(files, "exwa.db"))                   // Rust core session DB
        kill(File(files, "exwa.db-wal"))
        kill(File(files, "exwa.db-shm"))
        kill(File(files, "logs"))                      // engine logs
        kill(File(files, FILE))                        // the crash log itself
        kill(File(files, HEARTBEAT))                   // the heartbeat marker
        runCatching {
            // SharedPreferences xml lives next to filesDir: <data>/shared_prefs/<name>.xml
            kill(File(ctx.filesDir.parentFile, "shared_prefs/${PREFS}.xml"))
        }
        markAlive()
        return wiped
    }
}
