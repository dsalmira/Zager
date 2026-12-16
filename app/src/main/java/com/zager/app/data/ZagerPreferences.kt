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
    val serverUrl: String = "[https://zager-server.24hpage.workers.dev](https://zager-server.24hpage.workers.dev)"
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
            serverUrl = prefs.getString(KEY_SERVER_URL, "[https://zager-server.24hpage.workers.dev](https://zager-server.24hpage.workers.dev)") ?: "[https://zager-server.24hpage.workers.dev](https://zager-server.24hpage.workers.dev)"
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

    fun setServerUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        prefs.edit().putString(KEY_SERVER_URL, cleaned).apply()
        _settings.value = _settings.value.copy(serverUrl = cleaned)
    }

    fun saveAuthToken(token: String) {
        prefs.edit().putString(KEY_AUTH_TOKEN, token).apply()
    }

    fun getAuthToken(): String? = prefs.getString(KEY_AUTH_TOKEN, null)

    fun clearAuthToken() {
        prefs.edit().remove(KEY_AUTH_TOKEN).apply()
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
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_ACCENT = "accent_key"
        private const val KEY_NOTIFICATIONS = "notifications_enabled"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_REMINDERS = "reminders_json"
    }
}
