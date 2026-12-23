package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import java.io.File
import java.io.IOException

/** Basic profile fields read from a transferred database's `users` table. */
data class InstalledAccountInfo(
    val username: String,
    val name: String,
    val profilePicture: String?,
)

/**
 * The one local database of this phone (file: databases/pingpong.db). It belongs to ONE account.
 *
 *  - login, database missing            -> created from assets/pingpong_schema_v1.sql
 *  - login, same account as the owner   -> kept as it is (only account.device_id is updated,
 *                                          because every login gets a new device id from the server)
 *  - login, a different account         -> the old database is deleted and a new one is created
 *  - logout                             -> nothing happens, the database stays
 *
 * Blocking calls: use them from Dispatchers.IO.
 */
object LocalDatabase {

    private const val TAG = "PingPongDb"
    private const val DB_NAME = "pingpong.db"
    private const val DB_VERSION = 2 // v2: v_chat_list picks latest message by timestamp, not null seq
    private const val SCHEMA_ASSET = "pingpong_schema_v1.sql"

    private lateinit var appContext: Context
    private var helper: DbHelper? = null

    /** Call once (MainActivity.onCreate). */
    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
    }

    /**
     * Makes sure the database exists and belongs to [userId]. Call it right after a successful
     * login, and once at app start when a session already exists.
     */
    @Synchronized
    fun ensureForUser(userId: Int, deviceId: Int) {
        closeHelper()

        var db = try {
            openDb()
        } catch (e: Exception) {
            Log.e(TAG, "Local database is unreadable, recreating it", e)
            closeHelper()
            appContext.deleteDatabase(DB_NAME)
            openDb()
        }

        val owner = runCatching { readOwner(db) } // Result<Int?>
        when {
            owner.isFailure || (owner.getOrNull() != null && owner.getOrNull() != userId) -> {
                // unreadable, or it belongs to another account: start from zero
                Log.d(TAG, "Database belongs to another account (or is broken): deleting it")
                closeHelper()
                appContext.deleteDatabase(DB_NAME) // also removes the -journal file
                db = openDb()
                insertAccount(db, userId, deviceId)
            }
            owner.getOrNull() == null -> insertAccount(db, userId, deviceId) // brand-new database
            else -> updateDeviceId(db, deviceId) // same account logging in again
        }
    }

    /** The open database of the logged-in user. Never call it on the main thread. */
    @Synchronized
    fun database(): SQLiteDatabase {
        helper?.let { return it.writableDatabase }
        val s = AuthRepository.session.value
            ?: error("Nobody is logged in, so there is no local database to open")
        ensureForUser(s.userId, s.deviceId)
        return helper!!.writableDatabase
    }

    /**
     * Flushes WAL / closes the helper cleanly and copies `pingpong.db` into [target].
     * Blocking: call from Dispatchers.IO only. The database reopens automatically on next use.
     */
    @Synchronized
    @Throws(IOException::class)
    fun exportSnapshot(target: File) {
        check(::appContext.isInitialized) { "LocalDatabase.init(context) was not called" }
        val db = database()
        try {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } catch (e: Exception) {
            Log.w(TAG, "WAL checkpoint before export failed", e)
        }
        closeHelper()

        val dbFile = appContext.getDatabasePath(DB_NAME)
        if (!dbFile.exists() || dbFile.length() == 0L) {
            throw IOException("Local database file is missing or empty")
        }
        target.parentFile?.mkdirs()
        dbFile.inputStream().use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (target.length() == 0L) {
            throw IOException("Database snapshot copy is empty")
        }
    }

    /**
     * Validates a decrypted SQLite snapshot file, replaces the local `pingpong.db` (and clears
     * stale WAL/SHM/journal files), updates `account.device_id` to [newDeviceId], and returns the
     * user's basic profile info read from the snapshot's `users` table.
     */
    @Synchronized
    @Throws(IOException::class)
    fun validateAndInstallSnapshot(
        source: File,
        expectedUserId: Int,
        newDeviceId: Int,
    ): InstalledAccountInfo {
        check(::appContext.isInitialized) { "LocalDatabase.init(context) was not called" }
        if (!source.exists() || source.length() < SQLITE_HEADER.size) {
            throw IOException("Transferred database file is invalid or empty")
        }
        val header = ByteArray(SQLITE_HEADER.size)
        source.inputStream().use { input ->
            if (input.read(header) != header.size || !header.contentEquals(SQLITE_HEADER)) {
                throw IOException("Transferred file is not a valid SQLite database")
            }
        }

        val info = try {
            SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READONLY).use { tempDb ->
                val owner = readOwner(tempDb)
                if (owner == null || owner != expectedUserId) {
                    throw IOException("Transferred database belongs to a different account")
                }
                tempDb.rawQuery(
                    "SELECT username, name, profile_pic FROM users WHERE user_id = ?",
                    arrayOf(expectedUserId.toString())
                ).use { c ->
                    if (c.moveToFirst()) {
                        InstalledAccountInfo(
                            username = if (c.isNull(0)) "" else c.getString(0),
                            name = if (c.isNull(1)) "" else c.getString(1),
                            profilePicture = if (c.isNull(2)) null else c.getString(2),
                        )
                    } else {
                        InstalledAccountInfo(username = "", name = "", profilePicture = null)
                    }
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Transferred database could not be opened", e)
        }

        closeHelper()
        val dbFile = appContext.getDatabasePath(DB_NAME)
        appContext.deleteDatabase(DB_NAME)
        File(dbFile.path + "-wal").delete()
        File(dbFile.path + "-shm").delete()
        File(dbFile.path + "-journal").delete()
        dbFile.parentFile?.mkdirs()

        source.inputStream().use { input ->
            dbFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        ensureForUser(expectedUserId, newDeviceId)
        return info
    }

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    // ---------------------------------------------------------------------------------------

    private fun openDb(): SQLiteDatabase {
        val h = DbHelper(appContext)
        val db = h.writableDatabase // creates the file + schema when it doesn't exist yet
        helper = h
        return db
    }

    private fun closeHelper() {
        helper?.close()
        helper = null
    }

    private fun readOwner(db: SQLiteDatabase): Int? =
        db.rawQuery("SELECT user_id FROM account WHERE id = 1", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else null
        }

    private fun insertAccount(db: SQLiteDatabase, userId: Int, deviceId: Int) {
        val values = ContentValues().apply {
            put("id", 1)
            put("user_id", userId)
            put("device_id", deviceId)
            put("created_at", System.currentTimeMillis())
        }
        db.insertOrThrow("account", null, values)
    }

    private fun updateDeviceId(db: SQLiteDatabase, deviceId: Int) {
        val values = ContentValues().apply { put("device_id", deviceId) }
        db.update("account", values, "id = 1", null)
    }

    // ---------------------------------------------------------------------------------------

    private class DbHelper(private val context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        // "PRAGMA foreign_keys = ON" must be set on every connection (the schema file says so)
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            val script = context.assets.open(SCHEMA_ASSET)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            for (statement in SqlScript.split(script)) db.execSQL(statement)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("DROP VIEW IF EXISTS v_chat_list")
                db.execSQL(
                    """
                    CREATE VIEW v_chat_list AS
                    SELECT
                        c.*,
                        lm.message_id   AS last_message_id,
                        lm.kind         AS last_message_kind,
                        lm.body         AS last_message_body,
                        lm.sender_id    AS last_message_sender_id,
                        lm.is_outgoing  AS last_message_is_outgoing,
                        lm.deleted_at   AS last_message_deleted_at,
                        COALESCE(lm.sent_at, lm.received_at, c.created_at, 0) AS last_activity_at,
                        (SELECT COUNT(*) FROM messages u
                          WHERE u.conversation_id = c.conversation_id
                            AND u.is_outgoing = 0
                            AND u.conversation_seq > c.last_read_seq
                            AND u.hidden_at IS NULL
                            AND u.deleted_at IS NULL) AS unread_count
                    FROM conversations c
                    LEFT JOIN messages lm ON lm.message_id = (
                        SELECT m.message_id FROM messages m
                         WHERE m.conversation_id = c.conversation_id AND m.hidden_at IS NULL
                         ORDER BY COALESCE(m.sent_at, m.received_at) DESC, COALESCE(m.conversation_seq, 0) DESC, m.message_id DESC
                         LIMIT 1)
                    """.trimIndent()
                )
            }
        }
    }
}

/**
 * Splits the schema file into single statements.
 * execSQL() runs ONE statement at a time, and the file has comments and triggers (a trigger
 * body contains ';' itself and only ends at "END;"), so a plain split(";") would break it.
 */
internal object SqlScript {

    private val endsWithEnd = Regex("\\bEND$", RegexOption.IGNORE_CASE)

    fun split(script: String): List<String> {
        // 1) remove "-- ..." comments
        val clean = script.lineSequence().joinToString("\n") { line ->
            val i = line.indexOf("--")
            if (i >= 0) line.substring(0, i) else line
        }

        // 2) cut at ';' (but not at a ';' inside a trigger body)
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in clean) {
            if (ch != ';') {
                current.append(ch)
                continue
            }
            val text = current.toString().trim()
            val insideTrigger = text.startsWith("CREATE TRIGGER", ignoreCase = true) &&
                    !endsWithEnd.containsMatchIn(text)
            if (insideTrigger) {
                current.append(ch)
                continue
            }
            // PRAGMA lines are skipped: foreign keys are set in onConfigure, and
            // user_version is set by SQLiteOpenHelper itself (DB_VERSION)
            if (text.isNotEmpty() && !text.startsWith("PRAGMA", ignoreCase = true)) {
                statements += text
            }
            current.clear()
        }
        return statements
    }
}
