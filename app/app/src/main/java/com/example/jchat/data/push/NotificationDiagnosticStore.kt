package com.example.jchat.data.push

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class NotificationDiagnosticEvent(
    val timestamp: Long,
    val stage: String,
    val status: String,
    val detail: String
)

object NotificationDiagnosticStore {
    private const val TAG = "JChatNotificationDiag"
    private const val PREFERENCES_NAME = "jchat_notification_diagnostics"
    private const val EVENTS_KEY = "events"
    private const val MAX_EVENTS = 60
    private val lock = Any()

    fun record(context: Context, stage: String, status: String, detail: String) {
        synchronized(lock) {
            val preferences = preferences(context)
            val events = try {
                JSONArray(preferences.getString(EVENTS_KEY, "[]"))
            } catch (exception: JSONException) {
                Log.e(TAG, "El historial de notificaciones estaba dañado.", exception)
                JSONArray()
            }
            events.put(
                JSONObject()
                    .put("timestamp", System.currentTimeMillis())
                    .put("stage", stage.take(80))
                    .put("status", status.take(40))
                    .put("detail", detail.replace('\n', ' ').replace('\r', ' ').take(300))
            )
            while (events.length() > MAX_EVENTS) {
                events.remove(0)
            }
            if (!preferences.edit().putString(EVENTS_KEY, events.toString()).commit()) {
                Log.e(TAG, "No se pudo guardar el historial de notificaciones.")
            }
        }
    }

    fun read(context: Context): List<NotificationDiagnosticEvent> {
        val raw = preferences(context).getString(EVENTS_KEY, "[]")
        return try {
            val events = JSONArray(raw)
            buildList {
                for (index in events.length() - 1 downTo 0) {
                    val event = events.getJSONObject(index)
                    add(
                        NotificationDiagnosticEvent(
                            timestamp = event.getLong("timestamp"),
                            stage = event.getString("stage"),
                            status = event.getString("status"),
                            detail = event.getString("detail")
                        )
                    )
                }
            }
        } catch (exception: JSONException) {
            Log.e(TAG, "No se pudo leer el historial de notificaciones.", exception)
            listOf(
                NotificationDiagnosticEvent(
                    timestamp = System.currentTimeMillis(),
                    stage = "HISTORIAL",
                    status = "ERROR",
                    detail = "No se pudo leer el historial local de diagnóstico."
                )
            )
        }
    }

    fun clear(context: Context): Boolean =
        preferences(context).edit().remove(EVENTS_KEY).commit()

    fun observe(context: Context, onChanged: () -> Unit): () -> Unit {
        val preferences = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == EVENTS_KEY) onChanged()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(
            PREFERENCES_NAME,
            Context.MODE_PRIVATE
        )
}
