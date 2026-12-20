package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository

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
    private const val DB_VERSION = 1 // same as "PRAGMA user_version = 1" in the schema file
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
            // Schema v1 only. Future migrations go here, e.g. if (oldVersion < 2) { ... }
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
