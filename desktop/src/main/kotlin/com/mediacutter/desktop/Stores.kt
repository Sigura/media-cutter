package com.mediacutter.desktop

import com.mediacutter.data.SettingsStore
import com.mediacutter.data.StoredSettings
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.SourceKey
import com.mediacutter.data.fs.TAG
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
class DesktopSettings : StoredSettings(JavaPrefsStore(Preferences.userRoot().node("media-cutter")))

private class JavaPrefsStore(private val prefs: Preferences) : SettingsStore {
    override fun getFloat(key: String, default: Float) = prefs.getFloat(key, default)
    override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
    override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
    override fun getString(key: String): String? = prefs.get(key, null)

    override fun write(values: Map<String, Any>) {
        for ((k, v) in values) {
            when (v) {
                is Float -> prefs.putFloat(k, v)
                is Int -> prefs.putInt(k, v)
                is Boolean -> prefs.putBoolean(k, v)
                is String -> prefs.put(k, v)
                else -> throw IllegalArgumentException("$k: ${v.javaClass}")
            }
        }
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
