package com.mediacutter.data.fs

import java.io.File

/** A file of a cut: path, size and mtime, so a draft for another version of it is not applied. */
data class SourceKey(val path: String, val size: Long, val mtime: Long) {
    companion object {
        fun of(f: File) = SourceKey(f.path, f.length(), f.lastModified())
    }
}

/** Cuts in progress (todo §13.1): one per source, so reopening the file continues the edit and a changed file starts over. Blocking: call on IO. */
interface Drafts {
    class Draft(
        val sources: List<SourceKey>,
        /** `CutCodec` text. */
        val cut: String,
        /** The current frame: source and frame index. */
        val source: Int,
        val frame: Int,
        val time: Long,
    )

    fun put(d: Draft)

    fun get(k: SourceKey): Draft?

    fun remove(k: SourceKey)

    /**
     * The newest draft of each file, newest first, for the home screen. A file saved over again
     * (same path, new size or mtime) leaves the draft of its old version behind; opening the path
     * never uses that one.
     */
    fun all(): List<Draft>
}
