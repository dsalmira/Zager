package com.zager.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class AppSettings(
    val darkMode: Boolean = true,
    val accentPreset: AccentPreset = AccentPreset.CYAN,
    val notificationsEnabled: Boolean = true,
    val serverUrl: String = ZagerPreferences.DEFAULT_SERVER_URL
)

class ZagerPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("zager_cf_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun loadSettings(): AppSettings {
        return AppSettings(
            darkMode = prefs.getBoolean(KEY_DARK_MODE, true),
            accentPreset = AccentPreset.fromKey(prefs.getString(KEY_ACCENT, AccentPreset.CYAN.key)),
            notificationsEnabled = prefs.getBoolean(KEY_NOTIFICATIONS, true),
            serverUrl = DEFAULT_SERVER_URL
        )
    }

    fun setDarkMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DARK_MODE, enabled).apply()
        _settings.value = _settings.value.copy(darkMode = enabled)
    }

    fun setAccentPreset(preset: AccentPreset) {
        prefs.edit().putString(KEY_ACCENT, preset.key).apply()
        _settings.value = _settings.value.copy(accentPreset = preset)
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS, enabled).apply()
        _settings.value = _settings.value.copy(notificationsEnabled = enabled)
    }

    fun saveAuthToken(token: String) {
        prefs.edit().putString(KEY_AUTH_TOKEN, token).apply()
    }

    fun getAuthToken(): String? = prefs.getString(KEY_AUTH_TOKEN, null)

    fun saveUserIdentity(userId: String, displayName: String) {
        prefs.edit()
            .putString(KEY_USER_ID, userId)
            .putString(KEY_USER_NAME, displayName)
            .apply()
    }

    fun getSavedUserId(): String? = prefs.getString(KEY_USER_ID, null)

    fun getSavedUserName(): String = prefs.getString(KEY_USER_NAME, "Tôi") ?: "Tôi"

    fun clearAuthToken() {
        prefs.edit()
            .remove(KEY_AUTH_TOKEN)
            .remove(KEY_USER_ID)
            .remove(KEY_USER_NAME)
            .apply()
    }

    fun loadReminders(): List<ReminderItem> {
        val raw = prefs.getString(KEY_REMINDERS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val result = mutableListOf<ReminderItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            result.add(
                ReminderItem(
                    id = obj.optLong("id"),
                    title = obj.optString("title"),
                    note = obj.optString("note"),
                    triggerTimeMillis = obj.optLong("triggerTimeMillis"),
                    isDone = obj.optBoolean("isDone")
                )
            )
        }
        return result.sortedBy { it.triggerTimeMillis }
    }

    fun saveReminders(list: List<ReminderItem>) {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("note", item.note)
                    put("triggerTimeMillis", item.triggerTimeMillis)
                    put("isDone", item.isDone)
                }
            )
        }
        prefs.edit().putString(KEY_REMINDERS, arr.toString()).apply()
    }

    companion object {
        const val DEFAULT_SERVER_URL = "https://zager-server.24hpage.workers.dev"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_ACCENT = "accent_key"
        private const val KEY_NOTIFICATIONS = "notifications_enabled"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_USER_NAME = "user_display_name"
        private const val KEY_REMINDERS = "reminders_json"
    }
}
