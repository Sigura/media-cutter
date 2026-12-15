package com.mediacutter.data.fs

import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** A file of a cut: path, size and mtime, so a draft for another version of it is not applied. */
data class SourceKey(val path: String, val size: Long, val mtime: Long) {
    companion object {
        fun of(f: File) = SourceKey(f.path, f.length(), f.lastModified())
    }
}

/**
 * Cuts in progress (todo §13.1), like Media Viewer's editor drafts: one small JSON file per source,
 * keyed by path + size + mtime, so reopening the file continues the edit and a changed file starts
 * over. Sources after the first are appended files. Blocking: call on IO.
 */
class Drafts(private val dir: File) {
    class Draft(
        val sources: List<SourceKey>,
        /** `CutCodec` text. */
        val cut: String,
        /** The current frame: source and frame index. */
        val source: Int,
        val frame: Int,
        val time: Long,
    )

    private fun fileFor(k: SourceKey) = File(dir, Integer.toHexString("${k.path}|${k.size}|${k.mtime}".hashCode()) + "_" + k.path.length + ".json")

    fun put(d: Draft) {
        try {
            dir.mkdirs()
            val f = fileFor(d.sources[0])
            val tmp = File(dir, f.name + ".tmp")
            val srcs = JSONArray()
            for (s in d.sources) srcs.put(JSONObject().put("path", s.path).put("size", s.size).put("mtime", s.mtime))
            tmp.writeText(
                JSONObject().put("sources", srcs).put("cut", d.cut).put("source", d.source).put("frame", d.frame)
                    .put("time", d.time).toString(),
            )
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the draft of ${d.sources[0].path}", e)
        }
    }

    fun get(k: SourceKey): Draft? = read(fileFor(k))?.takeIf { it.sources[0] == k }

    fun remove(k: SourceKey) {
        if (get(k) != null) fileFor(k).delete()
    }

    /**
     * The newest draft of each file, newest first, for the home screen. A file saved over again
     * (same path, new size or mtime) leaves the draft of its old version behind; opening the path
     * never uses that one.
     */
    fun all(): List<Draft> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { read(it) }
        .sortedByDescending { it.time }
        .distinctBy { it.sources[0].path }

    private fun read(f: File): Draft? = try {
        if (!f.isFile) {
            null
        } else {
            val o = JSONObject(f.readText())
            val a = o.getJSONArray("sources")
            val srcs = (0 until a.length()).map { i ->
                val s = a.getJSONObject(i)
                SourceKey(s.getString("path"), s.getLong("size"), s.getLong("mtime"))
            }
            if (srcs.isEmpty()) null else Draft(srcs, o.getString("cut"), o.optInt("source"), o.optInt("frame"), o.optLong("time"))
        }
    } catch (e: IOException) {
        null
    } catch (e: JSONException) {
        null
    }
}
