package com.mediacutter.data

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

/** Where the settings are kept: SharedPreferences on Android, the Java preferences on the desktop. */
interface SettingsStore {
    fun getFloat(key: String, default: Float): Float
    fun getInt(key: String, default: Int): Int
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getString(key: String): String?

    /** Writes every value (Float, Int, Boolean or String) of [values]. */
    fun write(values: Map<String, Any>)
}

/** The editor's settings in [store] under the same keys on both platforms; read once at start. */
open class StoredSettings(private val store: SettingsStore) {
    private val _value = MutableStateFlow(
        CutSettings(
            sensitivity = store.getFloat("sensitivity", 0.5f),
            limitSec = store.getFloat("limitSec", 5f).toDouble(),
            minSec = store.getFloat("minSec", 0f).toDouble(),
            hideRemoved = store.getBoolean("hideRemoved", false),
            saveMode = if (store.getString("saveMode") == SaveMode.KEYFRAMES.name) SaveMode.KEYFRAMES else SaveMode.EXACT,
            quality = Quality.entries.firstOrNull { it.name == store.getString("quality") } ?: Quality.SAME,
            clipFrames = store.getInt("clipFrames", DatasetClips.FRAMES),
            clipsPerFile = store.getInt("clipsPerFile", DatasetClips.PER_FILE),
            hevc = store.getBoolean("hevc", false),
            lossyGif = store.getBoolean("lossyGif", false),
        ),
    )
    val value: StateFlow<CutSettings> = _value.asStateFlow()

    fun update(f: (CutSettings) -> CutSettings) {
        val s = f(_value.value)
        _value.value = s
        store.write(
            mapOf(
                "sensitivity" to s.sensitivity,
                "limitSec" to s.limitSec.toFloat(),
                "minSec" to s.minSec.toFloat(),
                "hideRemoved" to s.hideRemoved,
                "saveMode" to s.saveMode.name,
                "quality" to s.quality.name,
                "clipFrames" to s.clipFrames,
                "clipsPerFile" to s.clipsPerFile,
                "hevc" to s.hevc,
                "lossyGif" to s.lossyGif,
            ),
        )
    }
}
