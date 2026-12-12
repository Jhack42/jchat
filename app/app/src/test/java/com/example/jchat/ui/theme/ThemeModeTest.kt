package com.example.jchat.ui.theme

import com.example.jchat.core.navigation.AppViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {
    @Test
    fun appStartsInDarkMode() {
        assertTrue(AppViewModel().darkTheme.value == true)
    }

    @Test
    fun cyclesDarkLightSystemAndShowsTheNextModeIcon() {
        assertEquals(ThemeMode.DARK, ThemeMode.fromDarkSetting(true))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromDarkSetting(false))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromDarkSetting(null))
        assertEquals(ThemeMode.LIGHT, ThemeMode.DARK.next())
        assertEquals("light_mode", ThemeMode.DARK.nextIcon)
        assertEquals(ThemeMode.SYSTEM, ThemeMode.LIGHT.next())
        assertEquals("brightness_auto", ThemeMode.LIGHT.nextIcon)
        assertEquals(ThemeMode.DARK, ThemeMode.SYSTEM.next())
        assertEquals("dark_mode", ThemeMode.SYSTEM.nextIcon)
    }
}
