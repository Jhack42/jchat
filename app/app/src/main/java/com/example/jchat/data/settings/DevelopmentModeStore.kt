package com.example.jchat.data.settings

import android.content.Context

data class DevelopmentModeSettings(
    val enabled: Boolean = false,
    val showMessageCopy: Boolean = true,
    val showEncryptionStatus: Boolean = true
)

class DevelopmentModeStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("jchat_development", Context.MODE_PRIVATE)

    fun read(): DevelopmentModeSettings = DevelopmentModeSettings(
        enabled = preferences.getBoolean(ENABLED_KEY, false),
        showMessageCopy = preferences.getBoolean(SHOW_MESSAGE_COPY_KEY, true),
        showEncryptionStatus = preferences.getBoolean(SHOW_ENCRYPTION_STATUS_KEY, true)
    )

    fun save(settings: DevelopmentModeSettings) {
        preferences.edit()
            .putBoolean(ENABLED_KEY, settings.enabled)
            .putBoolean(SHOW_MESSAGE_COPY_KEY, settings.showMessageCopy)
            .putBoolean(SHOW_ENCRYPTION_STATUS_KEY, settings.showEncryptionStatus)
            .apply()
    }

    private companion object {
        const val ENABLED_KEY = "enabled"
        const val SHOW_MESSAGE_COPY_KEY = "show_message_copy"
        const val SHOW_ENCRYPTION_STATUS_KEY = "show_encryption_status"
    }
}
