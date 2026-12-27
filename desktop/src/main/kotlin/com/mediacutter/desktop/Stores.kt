package com.mediacutter.desktop

import com.mediacutter.data.CutSettings
import com.mediacutter.data.SaveMode
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.SourceKey
import com.mediacutter.data.fs.TAG
import com.mediacutter.domain.DatasetClips
import com.mediacutter.domain.Quality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.util.Properties
import java.util.prefs.Preferences

/** Where the app keeps its files: the XDG data and cache folders. */
object Dirs {
    private fun xdg(name: String, fallback: String): File =
        System.getenv(name)?.takeIf { it.isNotBlank() }?.let(::File) ?: File(System.getProperty("user.home"), fallback)

    val data: File = File(xdg("XDG_DATA_HOME", ".local/share"), "media-cutter")
    val cache: File = File(xdg("XDG_CACHE_HOME", ".cache"), "media-cutter")
}

/** The editor's settings in the Java preferences (~/.java/.userPrefs), with the Android app's keys. */
class DesktopSettings {
    private val prefs = Preferences.userRoot().node("media-cutter")
    private val _value = MutableStateFlow(
        CutSettings(
            sensitivity = prefs.getFloat("sensitivity", 0.5f),
            limitSec = prefs.getFloat("limitSec", 5f).toDouble(),
            minSec = prefs.getFloat("minSec", 0f).toDouble(),
            hideRemoved = prefs.getBoolean("hideRemoved", false),
            saveMode = if (prefs.get("saveMode", null) == SaveMode.KEYFRAMES.name) SaveMode.KEYFRAMES else SaveMode.EXACT,
            quality = Quality.entries.firstOrNull { it.name == prefs.get("quality", null) } ?: Quality.SAME,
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
        prefs.putFloat("sensitivity", s.sensitivity)
        prefs.putFloat("limitSec", s.limitSec.toFloat())
        prefs.putFloat("minSec", s.minSec.toFloat())
        prefs.putBoolean("hideRemoved", s.hideRemoved)
        prefs.put("saveMode", s.saveMode.name)
        prefs.put("quality", s.quality.name)
        prefs.putInt("clipFrames", s.clipFrames)
        prefs.putInt("clipsPerFile", s.clipsPerFile)
        prefs.putBoolean("hevc", s.hevc)
        prefs.putBoolean("lossyGif", s.lossyGif)
    }
}

/** [Drafts] as one properties file per source, keyed like the Android app's JSON files. */
class PropertiesDrafts(private val dir: File) : Drafts {
    private fun fileFor(k: SourceKey) = File(dir, Integer.toHexString("${k.path}|${k.size}|${k.mtime}".hashCode()) + "_" + k.path.length + ".properties")

    override fun put(d: Drafts.Draft) {
        try {
            dir.mkdirs()
            val f = fileFor(d.sources[0])
            val tmp = File(dir, f.name + ".tmp")
            val p = Properties()
            p["sources"] = d.sources.size.toString()
            for ((i, s) in d.sources.withIndex()) {
                p["source.$i.path"] = s.path
                p["source.$i.size"] = s.size.toString()
                p["source.$i.mtime"] = s.mtime.toString()
            }
            p["cut"] = d.cut
            p["source"] = d.source.toString()
            p["frame"] = d.frame.toString()
            p["time"] = d.time.toString()
            tmp.outputStream().use { p.store(it, null) }
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the draft of ${d.sources[0].path}", e)
        }
    }

    override fun get(k: SourceKey): Drafts.Draft? = read(fileFor(k))?.takeIf { it.sources[0] == k }

    override fun remove(k: SourceKey) {
        if (get(k) != null) fileFor(k).delete()
    }

    override fun all(): List<Drafts.Draft> = (dir.listFiles { f -> f.name.endsWith(".properties") } ?: emptyArray())
        .mapNotNull { read(it) }
        .sortedByDescending { it.time }
        .distinctBy { it.sources[0].path }

    private fun read(f: File): Drafts.Draft? {
        if (!f.isFile) return null
        val p = Properties()
        try {
            f.inputStream().use { p.load(it) }
        } catch (e: IOException) {
            return null
        }
        val n = p.getProperty("sources")?.toIntOrNull() ?: return null
        val srcs = (0 until n).map { i ->
            SourceKey(
                p.getProperty("source.$i.path") ?: return null,
                p.getProperty("source.$i.size")?.toLongOrNull() ?: return null,
                p.getProperty("source.$i.mtime")?.toLongOrNull() ?: return null,
            )
        }
        val cut = p.getProperty("cut") ?: return null
        if (srcs.isEmpty()) return null
        return Drafts.Draft(
            srcs, cut, p.getProperty("source")?.toIntOrNull() ?: 0, p.getProperty("frame")?.toIntOrNull() ?: 0,
            p.getProperty("time")?.toLongOrNull() ?: 0L,
        )
    }
}
