package app.orubus.exwa.data

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.system.Os
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One process-local, read-only pool for the UI. No cursor or transaction
 * survives a read. Closing the last SQLite handle after every query causes
 * a WAL cleanup lock attempt while the engine is still writing.
 */
internal object HistoryAccess {
    private const val FLAGS = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
    private data class Identity(val path: String, val device: Long, val inode: Long)
    private data class Pool(val id: Identity, val db: SQLiteDatabase)
    private var active: Pool? = null

    private fun identity(file: File): Identity {
        val stat = try {
            Os.stat(file.path)
        } catch (_: android.system.ErrnoException) {
            throw SQLiteCantOpenDatabaseException("History unavailable")
        }
        return Identity(file.absolutePath, stat.st_dev, stat.st_ino)
    }

    // The platform default corruption handler may delete the database.
    // All recovery decisions belong to the native writer.
    private fun open(file: File) = SQLiteDatabase.openDatabase(file.path, null, FLAGS) { }

    @Synchronized private fun acquire(file: File): SQLiteDatabase {
        val id = identity(file)
        val pool = active
        if (pool?.id == id && pool.db.isOpen) {
            pool.db.acquireReference()
            return pool.db
        }
        val db = open(file)
        try {
            if (identity(file) != id) throw SQLiteCantOpenDatabaseException("History changed")
            db.acquireReference()
        } catch (error: Throwable) {
            db.close()
            throw error
        }
        active = Pool(id, db)
        pool?.db?.close()
        return db
    }

    suspend fun <T> read(file: File, query: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        // Engine-side readers use rotating backups. Never pin those snapshots.
        if (file.name != "exwa75.db") return@withContext open(file).use(query)
        var attempt = 0
        while (true) {
            try {
                val db = acquire(file)
                try {
                    return@withContext query(db)
                } finally {
                    db.releaseReference()
                }
            } catch (e: SQLiteException) {
                if (attempt >= 3 || (e !is SQLiteDatabaseLockedException &&
                    e !is SQLiteDiskIOException && e !is SQLiteCantOpenDatabaseException)) throw e
                delay(40L shl attempt++)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }
}
