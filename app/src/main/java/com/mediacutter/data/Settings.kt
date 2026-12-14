package com.mediacutter.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How a video is saved (todo §13.1). */
enum class SaveMode { EXACT, KEYFRAMES }

data class CutSettings(
    /** Scene sensitivity 0..1 (0.5 = the detector's rules as written). */
    val sensitivity: Float = 0.5f,
    /** Longest group in seconds; 0 = off. */
    val limitSec: Double = 5.0,
    val hideRemoved: Boolean = false,
    val saveMode: SaveMode = SaveMode.EXACT,
)

/** The editor's few settings, in SharedPreferences; read once at start (small, so on the main thread is fine). */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _value = MutableStateFlow(
        CutSettings(
            sensitivity = prefs.getFloat("sensitivity", 0.5f),
            limitSec = prefs.getFloat("limitSec", 5f).toDouble(),
            hideRemoved = prefs.getBoolean("hideRemoved", false),
            saveMode = if (prefs.getString("saveMode", null) == SaveMode.KEYFRAMES.name) SaveMode.KEYFRAMES else SaveMode.EXACT,
        ),
    )
    val value: StateFlow<CutSettings> = _value.asStateFlow()

    fun update(f: (CutSettings) -> CutSettings) {
        val s = f(_value.value)
        _value.value = s
        prefs.edit()
            .putFloat("sensitivity", s.sensitivity)
            .putFloat("limitSec", s.limitSec.toFloat())
            .putBoolean("hideRemoved", s.hideRemoved)
            .putString("saveMode", s.saveMode.name)
            .apply()
    }
}
