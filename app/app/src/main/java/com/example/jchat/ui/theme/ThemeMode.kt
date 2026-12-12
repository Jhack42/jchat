package com.example.jchat.ui.theme

enum class ThemeMode(val darkSetting: Boolean?, val nextIcon: String) {
    DARK(true, "light_mode"),
    LIGHT(false, "brightness_auto"),
    SYSTEM(null, "dark_mode");

    fun next(): ThemeMode = when (this) {
        DARK -> LIGHT
        LIGHT -> SYSTEM
        SYSTEM -> DARK
    }

    companion object {
        fun fromDarkSetting(value: Boolean?): ThemeMode = when (value) {
            true -> DARK
            false -> LIGHT
            null -> SYSTEM
        }
    }
}
