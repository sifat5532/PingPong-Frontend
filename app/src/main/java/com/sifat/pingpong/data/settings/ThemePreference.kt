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
