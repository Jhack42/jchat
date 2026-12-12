package com.example.jchat.data.settings

import android.content.Context
import com.example.jchat.ui.theme.ThemeMode

class ThemeModeStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("jchat_appearance", Context.MODE_PRIVATE)

    fun read(): ThemeMode = preferences.getString(THEME_MODE_KEY, null)
        ?.let { value -> ThemeMode.entries.firstOrNull { it.name == value } }
        ?: ThemeMode.DARK

    fun save(mode: ThemeMode) {
        preferences.edit().putString(THEME_MODE_KEY, mode.name).apply()
    }

    private companion object {
        const val THEME_MODE_KEY = "theme_mode"
    }
}
