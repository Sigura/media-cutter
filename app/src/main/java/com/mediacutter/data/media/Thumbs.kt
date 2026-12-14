package com.mediacutter.data.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.mediacutter.data.fs.TAG
import com.mediacutter.domain.FrameTable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.TreeMap

/** A thumbnail wanted on the filmstrip: [frame] of [source]; [exact] = that very frame, else its keyframe will do. */
data class ThumbRequest(val source: Int, val frame: Int, val exact: Boolean)

/**
 * Filmstrip thumbnails (todo §13.1): only what is on screen is decoded, newest request set first;
 * while one loads, the nearest decoded frame of the same source stands in. Videos decode with one
 * `MediaMetadataRetriever` per source on its own thread (Media Viewer README §3.4); animations
 * get the frames their analysis decodes, and decode the rest on demand.
 */
class Thumbs(private val scope: CoroutineScope, private val heightPx: Int) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private class PerSource(val source: Source, val table: FrameTable) {
        /** One thread per source: the retriever is used, and released, only there. */
        val thread = Dispatchers.IO.limitedParallelism(1)
        @Volatile var closed = false
        val frames = TreeMap<Int, ImageBitmap>()
        var wanted: List<ThumbRequest> = emptyList()
        var job: Job? = null
        var retriever: MediaMetadataRetriever? = null
        var anim: AnimDecoder? = null
    }

    private val lock = Any()
    private val all = ArrayList<PerSource>()
    private val order = LinkedHashMap<Long, Unit>(256, 0.75f, true)

    /** Bumped whenever a thumbnail arrives, so the strip redraws. */
    var version by mutableIntStateOf(0)
        private set

    fun add(source: Source, table: FrameTable) = synchronized(lock) { all.add(PerSource(source, table)) }

    fun width(source: Int): Int = synchronized(lock) {
        val s = all.getOrNull(source)?.source ?: return heightPx
        if (s.height <= 0) heightPx else (heightPx.toLong() * s.width / s.height).toInt().coerceIn(heightPx / 3, heightPx * 3)
    }

    /** The thumbnail of [frame], or the nearest one decoded so far; null when the source has none yet. */
    fun nearest(source: Int, frame: Int): ImageBitmap? = synchronized(lock) {
        val m = all.getOrNull(source)?.frames ?: return null
        val lo = m.floorEntry(frame)
        val hi = m.ceilingEntry(frame)
        when {
            lo == null -> hi?.value
            hi == null -> lo.value
            frame - lo.key <= hi.key - frame -> lo.value
            else -> hi.value
        }
    }

    private fun has(source: Int, frame: Int) = synchronized(lock) { all.getOrNull(source)?.frames?.containsKey(frame) == true }

    /** Stores a decoded animation frame (from the analysis), scaled to the strip; keeps every [keepEvery]th. */
    fun putAnimFrame(source: Int, index: Int, canvas: IntArray, w: Int, h: Int, keepEvery: Int) {
        if (index % keepEvery != 0 || has(source, index)) return
        put(source, index, scaled(canvas, w, h))
    }

    private val channels = HashMap<Int, List<ThumbRequest>>()

    /**
     * Replaces what view [channel] (the strip, the scenes grid) wants on screen; anything no view
     * wants any more is not decoded.
     */
    fun request(channel: Int, requests: List<ThumbRequest>) {
        val bySource = synchronized(lock) {
            channels[channel] = requests
            channels.values.flatten().groupBy { it.source }
        }
        synchronized(lock) {
            for ((i, ps) in all.withIndex()) {
                val want = (bySource[i] ?: emptyList()).filter { !ps.frames.containsKey(target(ps, it)) }
                ps.wanted = want
                if (want.isNotEmpty() && ps.job?.isActive != true) ps.job = scope.launch(ps.thread) { work(i, ps) }
            }
        }
    }

    /** The frame a request will actually show: a keyframe unless [ThumbRequest.exact]. */
    private fun target(ps: PerSource, r: ThumbRequest) =
        if (r.exact || ps.source !is Source.Video) r.frame else ps.table.keyframeAtOrBefore(r.frame)

    private fun work(index: Int, ps: PerSource) {
        while (!ps.closed) {
            val r = synchronized(lock) {
                val next = ps.wanted.firstOrNull { !ps.frames.containsKey(target(ps, it)) } ?: return
                ps.wanted = ps.wanted - next
                next
            }
            val frame = target(ps, r)
            val bmp = try {
                when (val s = ps.source) {
                    is Source.Video -> videoFrame(ps, s, frame, r.exact)
                    is Source.Animated -> animFrame(ps, s, frame)
                }
            } catch (e: IOException) {
                Log.w(TAG, "No thumbnail for frame $frame of ${ps.source.path}", e)
                null
            } catch (e: IllegalStateException) {
                Log.w(TAG, "No thumbnail for frame $frame of ${ps.source.path}", e)
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "No thumbnail for frame $frame of ${ps.source.path}", e)
                null
            } ?: continue
            put(index, frame, bmp)
        }
    }

    private fun videoFrame(ps: PerSource, s: Source.Video, frame: Int, exact: Boolean): ImageBitmap? {
        val r = ps.retriever ?: MediaMetadataRetriever().also {
            it.setDataSource(s.path)
            ps.retriever = it
        }
        val us = ps.table.baseUs + ps.table.timeUs(frame)
        val option = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        val w = (heightPx.toLong() * s.width / s.height.coerceAtLeast(1)).toInt().coerceAtLeast(1)
        val bmp = if (Build.VERSION.SDK_INT >= 27) {
            r.getScaledFrameAtTime(us, option, w, heightPx)
        } else {
            r.getFrameAtTime(us, option)?.let { b -> Bitmap.createScaledBitmap(b, w, heightPx, true).also { if (it !== b) b.recycle() } }
        }
        return bmp?.asImageBitmap()
    }

    private fun animFrame(ps: PerSource, s: Source.Animated, frame: Int): ImageBitmap? {
        var d = ps.anim
        // Going on is cheaper than starting over, unless a start frame is nearer.
        if (d == null || d.index >= frame || s.info.startFor(frame) > d.index) {
            d?.close()
            d = Anim.open(s.file, s.info, frame)
            ps.anim = d
        }
        while (d.index < frame) if (!d.next()) return null
        return scaled(d.canvas, s.info.width, s.info.height)
    }

    private fun scaled(canvas: IntArray, w: Int, h: Int): ImageBitmap {
        val full = Bitmap.createBitmap(canvas, w, h, Bitmap.Config.ARGB_8888)
        val tw = (heightPx.toLong() * w / h).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(full, tw, heightPx, true)
        if (small !== full) full.recycle()
        return small.asImageBitmap()
    }

    private fun put(source: Int, frame: Int, bmp: ImageBitmap) {
        synchronized(lock) {
            val ps = all.getOrNull(source) ?: return
            ps.frames[frame] = bmp
            val key = source.toLong() shl 32 or frame.toLong()
            order[key] = Unit
            while (order.size > MAX) {
                val old = order.keys.first()
                order.remove(old)
                all.getOrNull((old ushr 32).toInt())?.frames?.remove(old.toInt())
            }
        }
        scope.launch(Dispatchers.Main) { version++ }
    }

    /** Stops decoding; each source's decoder is released on its own thread, after the frame it may be on. */
    fun close() {
        synchronized(lock) {
            for (ps in all) {
                ps.closed = true
                ps.job?.cancel()
                cleanup.launch(ps.thread) {
                    try {
                        ps.retriever?.release()
                    } catch (e: IOException) {
                        Log.w(TAG, "Retriever release failed", e)
                    }
                    ps.anim?.close()
                }
            }
        }
    }

    private companion object {
        val cleanup = CoroutineScope(Dispatchers.IO)

        /** Thumbnails kept; a strip shows a few dozen, the rest makes scrolling back instant. */
        const val MAX = 600
    }
}
