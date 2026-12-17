package com.mediacutter.data

import android.content.Context
import com.mediacutter.domain.DatasetClips
import com.mediacutter.domain.Quality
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
    /** Shortest group in seconds; 0 = off. */
    val minSec: Double = 0.0,
    val hideRemoved: Boolean = false,
    val saveMode: SaveMode = SaveMode.EXACT,
    /** Bitrate of an *Exact* save against the source's. */
    val quality: Quality = Quality.SAME,
    /** *Dataset clips*: frames per window at 24 fps, and windows kept per file (0 = all). */
    val clipFrames: Int = DatasetClips.FRAMES,
    val clipsPerFile: Int = DatasetClips.PER_FILE,
    /** *Combine* writes HEVC instead of H.264 (when the device has an encoder). */
    val hevc: Boolean = false,
    /** *Combine* writes GIFs with lossy LZW (smaller, a little noisier). */
    val lossyGif: Boolean = false,
)

/** The editor's few settings, in SharedPreferences; read once at start (small, so on the main thread is fine). */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _value = MutableStateFlow(
        CutSettings(
            sensitivity = prefs.getFloat("sensitivity", 0.5f),
            limitSec = prefs.getFloat("limitSec", 5f).toDouble(),
            minSec = prefs.getFloat("minSec", 0f).toDouble(),
            hideRemoved = prefs.getBoolean("hideRemoved", false),
            saveMode = if (prefs.getString("saveMode", null) == SaveMode.KEYFRAMES.name) SaveMode.KEYFRAMES else SaveMode.EXACT,
            quality = Quality.entries.firstOrNull { it.name == prefs.getString("quality", null) } ?: Quality.SAME,
            clipFrames = prefs.getInt("clipFrames", DatasetClips.FRAMES),
            clipsPerFile = prefs.getInt("clipsPerFile", DatasetClips.PER_FILE),
            hevc = prefs.getBoolean("hevc", false),
            lossyGif = prefs.getBoolean("lossyGif", false),
        ),
    )
    val value: StateFlow<CutSettings> = _value.asStateFlow()

    fun update(f: (CutSettings) -> CutSettings) {
        val s = f(_value.value)
        _value.value = s
        prefs.edit()
            .putFloat("sensitivity", s.sensitivity)
            .putFloat("limitSec", s.limitSec.toFloat())
            .putFloat("minSec", s.minSec.toFloat())
            .putBoolean("hideRemoved", s.hideRemoved)
            .putString("saveMode", s.saveMode.name)
            .putString("quality", s.quality.name)
            .putInt("clipFrames", s.clipFrames)
            .putInt("clipsPerFile", s.clipsPerFile)
            .putBoolean("hevc", s.hevc)
            .putBoolean("lossyGif", s.lossyGif)
            .apply()
    }
}
