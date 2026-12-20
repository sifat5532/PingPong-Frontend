## A2. NEW FILE: `LocalDatabase.kt`

Right-click `com.sifat.pingpong.data` → **New → Package** → `local`. Then create the file below.

Path: `app/src/main/java/com/sifat/pingpong/data/local/LocalDatabase.kt`

```kotlin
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
```

## A3. EDIT `AuthRepository.kt`

File: `app/src/main/java/com/sifat/pingpong/data/auth/AuthRepository.kt`

**A3.1 Import.** Add it directly above `import com.sifat.pingpong.firebase.FcmTokenHelper`:

```kotlin
import android.util.Log
import com.sifat.pingpong.data.local.LocalDatabase        // <-- ADD
import com.sifat.pingpong.firebase.FcmTokenHelper
```

**A3.2 The call.** In `private suspend fun doLogin(...)`, near the end, find the `store.save(session)` block and the `_session.value = session` line. Add the new block between them:

```kotlin
        try {
            store.save(session)
        } catch (e: Exception) {
            return AuthResult.Failure("Couldn't store your login securely on this device.")
        }

        // ===== ADD FROM HERE =====
        // Local database: kept for the same account, wiped and recreated for a different one.
        // It runs BEFORE the session flips, so the database is ready when the main app appears.
        try {
            LocalDatabase.ensureForUser(session.userId, session.deviceId)
        } catch (e: Exception) {
            // Not fatal (the server login worked). It is retried when the database is needed next.
            Log.e(TAG, "Couldn't prepare the local database", e)
        }
        // ===== ADD UNTIL HERE =====

        _session.value = session
        return AuthResult.Success
```

Do not touch `logout()`. Not deleting the database there is exactly what you asked for.

---

# Part B: Dark mode resets after closing the app

The cause is that `rememberSaveable` only survives rotation, not closing the app. The choice has to be saved on disk.

## B1. NEW FILE: `ThemePreference.kt`

Right-click `com.sifat.pingpong.data` → **New → Package** → `settings`. Then create:

Path: `app/src/main/java/com/sifat/pingpong/data/settings/ThemePreference.kt`

```kotlin
package com.sifat.pingpong.data.settings

import android.content.Context

/** Remembers the dark/light choice made in the Profile tab. It stays after logout (it's a device setting). */
object ThemePreference {

    private const val PREFS_NAME = "pingpong_settings"
    private const val KEY_DARK = "dark_theme"

    /** null = the user never chose, so follow the system theme. */
    fun load(context: Context): Boolean? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return if (prefs.contains(KEY_DARK)) prefs.getBoolean(KEY_DARK, false) else null
    }

    fun save(context: Context, dark: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DARK, dark)
            .apply()
    }
}
```

## B2. EDIT `MainActivity.kt` (database start-up and theme, all in one file)

File: `app/src/main/java/com/sifat/pingpong/MainActivity.kt`

**Imports.** Add these five lines in their places:

```kotlin
import android.os.Bundle
import android.util.Log                                          // <-- ADD (after android.os.Bundle)
```
```kotlin
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope                         // <-- ADD (after ContextCompat)
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalDatabase               // <-- ADD
import com.sifat.pingpong.data.settings.ThemePreference          // <-- ADD
import com.sifat.pingpong.data.ws.WebSocketManager
```
And these two at the very end of the import list, after `import com.sifat.pingpong.ui.theme.PingPongTheme`:
```kotlin
import kotlinx.coroutines.Dispatchers                            // <-- ADD
import kotlinx.coroutines.launch                                 // <-- ADD
```

**`onCreate`.** Find these lines:

```kotlin
        AuthRepository.init(applicationContext)
        WebSocketManager.start()
```
and put the new block between them:

```kotlin
        AuthRepository.init(applicationContext)

        // ===== ADD FROM HERE =====
        LocalDatabase.init(applicationContext)
        // App restarted while logged in: make sure the database exists and belongs to this user.
        AuthRepository.session.value?.let { s ->
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    LocalDatabase.ensureForUser(s.userId, s.deviceId)
                } catch (e: Exception) {
                    Log.e("PingPongDb", "Couldn't prepare the local database", e)
                }
            }
        }
        // ===== ADD UNTIL HERE =====

        WebSocketManager.start()
```

**Theme state.** Inside `setContent { ... }`, replace these three lines:

```kotlin
            val systemDark = isSystemInDarkTheme()
            // Starts from the system theme; the Profile tab switch changes it. (Not persisted yet.)
            var darkTheme by rememberSaveable { mutableStateOf(systemDark) }
```
with:

```kotlin
            val systemDark = isSystemInDarkTheme()
            // First launch: follow the system theme. After that: the saved choice from the Profile tab.
            var darkTheme by rememberSaveable {
                mutableStateOf(ThemePreference.load(this@MainActivity) ?: systemDark)
            }
```

**Saving the choice.** Further down in the same file, replace:

```kotlin
                    PingPongApp(
                        darkTheme = darkTheme,
                        onDarkThemeChange = { darkTheme = it }
                    )
```
with:

```kotlin
                    PingPongApp(
                        darkTheme = darkTheme,
                        onDarkThemeChange = {
                            darkTheme = it
                            ThemePreference.save(this@MainActivity, it)
                        }
                    )
```

---

# Part C: Text that stays dark in dark mode

The cause is that a `Text` with no explicit color uses `LocalContentColor`, and that defaults to **black** unless a `Surface` or `Scaffold` is above it. The Chats list sits inside a `Scaffold`, so it looked fine. These screens sit outside one, so they stayed black:

- Login and Register
- New chat (the `user:search` list)
- Edit profile
- the conversation title

One fix in the theme covers all of them.

## C1. EDIT `Theme.kt`

File: `app/src/main/java/com/sifat/pingpong/ui/theme/Theme.kt`

**Imports.** Add these three next to the existing imports:

```kotlin
import androidx.compose.foundation.layout.fillMaxSize   // <-- ADD
import androidx.compose.material3.Surface                // <-- ADD
import androidx.compose.ui.Modifier                      // <-- ADD
```

**The function.** At the bottom of the file, replace the whole `PingPongTheme` function:

```kotlin
@Composable
fun PingPongTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val scheme = (if (darkTheme) DarkColors else LightColors).animated()
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography, // from the existing Type.kt
        content = content
    )
}
```
with:

```kotlin
@Composable
fun PingPongTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val scheme = (if (darkTheme) DarkColors else LightColors).animated()
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography, // from the existing Type.kt
    ) {
        // FIX: without a Surface, every Text with no explicit color is BLACK (Compose's default
        // content color), which is unreadable in dark mode. This makes the default text color
        // follow the theme everywhere in the app.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            content = content
        )
    }
}
```

---

# Part D (recommended): keep the database out of cloud backup

Your manifest has `allowBackup="true"`. The database stores message text unencrypted, so Google's cloud backup could copy it. Your E2EE messages should not leave the phone that way. The lines below are the same kind of exclusion you already use for the session file.

**`app/src/main/res/xml/backup_rules.xml`.** Add inside `<full-backup-content>`:
```xml
    <exclude domain="sharedpref" path="pingpong_secure.xml" />
    <exclude domain="database" path="pingpong.db" />        <!-- ADD -->
```

**`app/src/main/res/xml/data_extraction_rules.xml`.** Add one line inside **both** `<cloud-backup>` and `<device-transfer>`:
```xml
        <exclude domain="sharedpref" path="pingpong_secure.xml" />
        <exclude domain="database" path="pingpong.db" />    <!-- ADD -->
```

---
