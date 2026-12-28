package com.mediacutter.data.fs

import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * [Drafts] in files, like Media Viewer's editor drafts: one small JSON file per source,
 * keyed by path + size + mtime, so reopening the file continues the edit and a changed file starts
 * over. Sources after the first are appended files. Blocking: call on IO.
 */
class JsonDrafts(private val dir: File) : Drafts {
    private fun fileFor(k: SourceKey) = File(dir, Integer.toHexString("${k.path}|${k.size}|${k.mtime}".hashCode()) + "_" + k.path.length + ".json")

    override fun put(d: Drafts.Draft) {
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

    override fun get(k: SourceKey): Drafts.Draft? = read(fileFor(k))?.takeIf { it.sources[0] == k }

    override fun remove(k: SourceKey) {
        if (get(k) != null) fileFor(k).delete()
    }

    override fun all(): List<Drafts.Draft> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { read(it) }
        .sortedByDescending { it.time }
        .distinctBy { it.sources[0].path }

    private fun read(f: File): Drafts.Draft? = try {
        if (!f.isFile) {
            null
        } else {
            val o = JSONObject(f.readText())
            val a = o.getJSONArray("sources")
            val srcs = (0 until a.length()).map { i ->
                val s = a.getJSONObject(i)
                SourceKey(s.getString("path"), s.getLong("size"), s.getLong("mtime"))
            }
            if (srcs.isEmpty()) null else Drafts.Draft(srcs, o.getString("cut"), o.optInt("source"), o.optInt("frame"), o.optLong("time"))
        }
    } catch (e: IOException) {
        null
    } catch (e: JSONException) {
        null
    }
}
