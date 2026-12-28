package com.mediacutter.data.media

import com.mediacutter.data.anim.GifFormatException
import com.mediacutter.data.fs.FileTypes
import com.mediacutter.data.meta.MetaStore
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.Grey
import com.mediacutter.domain.model.MediaType
import java.io.File
import java.io.IOException

/** A file open in the editor: a video or an animated image (todo §13.1). */
sealed class Source(val file: File) {
    val path: String get() = file.path
    val size: Long = file.length()
    val mtime: Long = file.lastModified()
    abstract val width: Int
    abstract val height: Int

    class Video(file: File, val info: VideoInfo, val frames: VideoReader) : Source(file) {
        private val turned = info.rotation == 90 || info.rotation == 270
        override val width get() = if (turned) info.height else info.width
        override val height get() = if (turned) info.width else info.height
    }

    class Animated(file: File, val info: AnimInfo) : Source(file) {
        override val width get() = info.width
        override val height get() = info.height
    }
}

/** The result of [Sources.open]: a source and its frame table, or why it can't be edited. */
sealed class Opened {
    class Ok(val source: Source, val table: FrameTable) : Opened()
    class Unsupported(val message: String) : Opened()
}

object Sources {
    /** Videos longer than this are analysed only on *Find scenes* (todo §13.1). */
    const val AUTO_ANALYSIS_MAX_US = 10 * 60 * 1_000_000L

    /**
     * Opens [file] for editing: the frame table comes from [meta] when the file is unchanged,
     * else from the container; videos go to the platform's [video] reader, null where there is none.
     * Blocking; never throws for a bad file, it says why instead.
     */
    fun open(file: File, meta: MetaStore, video: ((String) -> VideoReader)?, isCancelled: () -> Boolean, progress: (Float) -> Unit = {}): Opened {
        if (!file.isFile) return Opened.Unsupported("The file is gone: ${file.path}")
        if (!file.canRead()) return Opened.Unsupported("The file can't be read. Is storage access allowed?")
        return try {
            val kind = FileTypes.detect(file)
            when {
                kind.type == MediaType.VIDEO -> if (video == null) Opened.Unsupported("Videos need ffmpeg, which isn't installed.") else openVideo(file, meta, video(file.path), isCancelled, progress)
                else -> openAnimated(file, meta, isCancelled)
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: GifFormatException) {
            Opened.Unsupported("This GIF is broken: ${e.message}")
        } catch (e: IOException) {
            Opened.Unsupported("Can't read this file: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: IllegalArgumentException) {
            Opened.Unsupported("This file's format isn't supported (${e.message ?: "unknown"})")
        } catch (e: IllegalStateException) {
            Opened.Unsupported("This file's format isn't supported (${e.message ?: "unknown"})")
        }
    }

    private fun openVideo(file: File, meta: MetaStore, frames: VideoReader, isCancelled: () -> Boolean, progress: (Float) -> Unit): Opened {
        val info = frames.info()
        if (!info.decodable) return Opened.Unsupported("This device can't decode this video (${info.mime}).")
        val src = Source.Video(file, info, frames)
        val cached = meta.get(file.path, src.size, src.mtime)
        val table = cached ?: frames.table(isCancelled, progress)
        if (cached == null) meta.put(file.path, src.size, src.mtime, table)
        return Opened.Ok(src, table)
    }

    private fun openAnimated(file: File, meta: MetaStore, isCancelled: () -> Boolean): Opened {
        val info = Anim.info(file, isCancelled) ?: return Opened.Unsupported("This image isn't animated: there are no frames to cut.")
        val src = Source.Animated(file, info)
        val cached = meta.get(file.path, src.size, src.mtime)?.takeIf { it.count == info.frameCount }
        return Opened.Ok(src, cached ?: FrameTable.fromDelays(info.delaysMs))
    }

    /**
     * Analyses [source] from frame [from] of [table] on (todo §13.1): [update] gets the table with
     * the new values about four times a second, [thumb] each decoded animation frame (for the
     * filmstrip). Blocking and cancellable; the last table is also cached.
     */
    fun analyse(
        source: Source,
        table: FrameTable,
        from: Int,
        meta: MetaStore,
        isCancelled: () -> Boolean,
        update: (FrameTable) -> Unit,
        thumb: (Int, IntArray, Int, Int) -> Unit = { _, _, _, _ -> },
    ) {
        var t = table
        val apply = { first: Int, d: FloatArray, m: FloatArray, upTo: Int ->
            t = t.withAnalysis(first, d, m, maxOf(upTo, t.analysed))
            update(t)
        }
        try {
            when (source) {
                is Source.Video -> source.frames.analyse(t, from, t.count, isCancelled, apply)
                is Source.Animated -> analyseAnimated(source, t, from, isCancelled, apply, thumb)
            }
        } finally {
            if (t.analysed > table.analysed) meta.put(source.path, source.size, source.mtime, t)
        }
    }

    /** The grey pictures of frames [from] until [until] (exclusive) of [source], each to [each] in a reused buffer. Blocking. */
    fun greys(source: Source, table: FrameTable, from: Int, until: Int, isCancelled: () -> Boolean, each: (Int, ByteArray) -> Unit) {
        when (source) {
            is Source.Video -> source.frames.analyse(
                table, from, until, isCancelled, chunk = { _, _, _, _ -> },
                onGrey = { i, g -> if (i >= from) each(i, g) },
            )
            is Source.Animated -> Anim.open(source.file, source.info, from).use { dec ->
                val grey = ByteArray(Grey.SIZE * Grey.SIZE)
                while (dec.next()) {
                    if (isCancelled()) throw InterruptedException()
                    val i = dec.index
                    if (i >= until) break
                    if (i < from) continue
                    Grey.fromArgb(dec.canvas, source.info.width, source.info.height, grey)
                    each(i, grey)
                }
            }
        }
    }

    private fun analyseAnimated(
        source: Source.Animated,
        table: FrameTable,
        from: Int,
        isCancelled: () -> Boolean,
        chunk: (Int, FloatArray, FloatArray, Int) -> Unit,
        thumb: (Int, IntArray, Int, Int) -> Unit,
    ) {
        val info = source.info
        val n = table.count
        Anim.open(source.file, info, from).use { dec ->
            val start = info.startFor(from)
            val grey = ByteArray(Grey.SIZE * Grey.SIZE)
            var prev: ByteArray? = null
            val diffs = FloatArray(n - start) { Float.NaN }
            val means = FloatArray(n - start) { Float.NaN }
            var flushed = start
            var last = System.nanoTime()
            fun flush() {
                val first = (flushed - 1).coerceAtLeast(start)
                val upTo = dec.index + 1
                if (upTo <= first) return
                chunk(first, diffs.copyOfRange(first - start, upTo - start), means.copyOfRange(first - start, upTo - start), upTo)
                flushed = upTo
                last = System.nanoTime()
            }
            while (dec.next()) {
                if (isCancelled()) throw InterruptedException()
                val i = dec.index
                thumb(i, dec.canvas, info.width, info.height)
                Grey.fromArgb(dec.canvas, info.width, info.height, grey)
                means[i - start] = Grey.mean(grey)
                prev?.let { diffs[i - 1 - start] = Grey.diff(it, grey) }
                grey.copyInto(prev ?: ByteArray(grey.size).also { prev = it })
                if (System.nanoTime() - last > 250_000_000L) flush()
            }
            flush()
        }
    }
}
