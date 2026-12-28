package com.mediacutter.data

import android.content.Context
import android.content.SharedPreferences

/** The editor's few settings, in SharedPreferences; read once at start (small, so on the main thread is fine). */
class Settings(context: Context) : StoredSettings(PrefsStore(context.getSharedPreferences("settings", Context.MODE_PRIVATE)))

private class PrefsStore(private val prefs: SharedPreferences) : SettingsStore {
    override fun getFloat(key: String, default: Float) = prefs.getFloat(key, default)
    override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
    override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun write(values: Map<String, Any>) {
        val e = prefs.edit()
        for ((k, v) in values) {
            when (v) {
                is Float -> e.putFloat(k, v)
                is Int -> e.putInt(k, v)
                is Boolean -> e.putBoolean(k, v)
                is String -> e.putString(k, v)
                else -> throw IllegalArgumentException("$k: ${v.javaClass}")
            }
        }
        e.apply()
    }
}
