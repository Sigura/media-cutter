package com.mediacutter.data.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.meta.MetaStore
import com.mediacutter.domain.Combine
import com.mediacutter.domain.CombineInput
import com.mediacutter.domain.CombineKind
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.Grey
import java.io.File

/**
 * A file given to *Combine*: what the rules see, its middle frame as a thumbnail, and the hashes
 * of the frames at a quarter, half and three quarters of it.
 */
class Probed(val file: File, val input: CombineInput, val thumb: Bitmap?, val hashes: List<Long>, val table: FrameTable?, val anim: AnimInfo?)

object CombineProbe {
    private const val THUMB_HEIGHT = 160

    /**
     * Blocking; a file that can't be read becomes an input of no kind, which the rules refuse with
     * its reason. [progress] goes from 0 to 1 while a video's frame table is read.
     */
    fun probe(file: File, meta: MetaStore, isCancelled: () -> Boolean, progress: (Float) -> Unit = {}): Probed {
        val o = Sources.open(file, meta, ::VideoFrames, isCancelled, progress)
        if (o !is Opened.Ok) return Probed(file, CombineInput(file.name, null, 0, 0, 0, 0, bytes = file.length()), null, emptyList(), null, null)
        val s = o.source
        val t = o.table
        val at = listOf(t.count / 4, t.count / 2, t.count * 3 / 4).distinct()
        val (input, pictures) = when (s) {
            is Source.Video -> {
                val i = s.info
                CombineInput(
                    file.name, CombineKind.VIDEO, s.width, s.height, t.count, t.endUs,
                    i.mime.removePrefix("video/"), i.bitrate, i.hasAudio, s.size,
                ) to videoFrames(s, at.map { t.baseUs + t.timeUs(it) })
            }
            is Source.Animated -> {
                val kind = if (s.info.kind == AnimKind.GIF) CombineKind.GIF else null
                CombineInput(file.name, kind, s.width, s.height, t.count, t.endUs, s.info.kind.ext, 0, false, s.size) to
                    animFrames(s, at)
            }
        }
        // Without a picture the name still has to differ between files: the path, size and time stand in.
        val hashes = pictures.map { hashOf(it) }.ifEmpty { listOf((file.path.hashCode().toLong() shl 32) xor s.size xor s.mtime) }
        val thumb = pictures.getOrNull(pictures.size / 2)
        pictures.forEach { if (it !== thumb) it.recycle() }
        return Probed(file, input, thumb, hashes, t, (s as? Source.Animated)?.info)
    }

    private fun videoFrames(s: Source.Video, times: List<Long>): List<Bitmap> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(s.path)
            val w = (THUMB_HEIGHT.toLong() * s.width / s.height.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            times.mapNotNull { us ->
                if (Build.VERSION.SDK_INT >= 27) {
                    r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, THUMB_HEIGHT)
                } else {
                    r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { b ->
                        Bitmap.createScaledBitmap(b, w, THUMB_HEIGHT, true).also { if (it !== b) b.recycle() }
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "No thumbnail for ${s.path}", e)
            emptyList()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "No thumbnail for ${s.path}", e)
            emptyList()
        } finally {
            r.release()
        }
    }

    /** Frames [at] (ascending) of an animation, decoded in one pass. */
    private fun animFrames(s: Source.Animated, at: List<Int>): List<Bitmap> {
        if (s.width <= 0 || s.height <= 0) return emptyList()
        val out = ArrayList<Bitmap>()
        Anim.open(s.file, s.info, at.first()).use { d ->
            for (frame in at) {
                while (d.index < frame) if (!d.next()) return out
                val full = Bitmap.createBitmap(d.canvas, s.width, s.height, Bitmap.Config.ARGB_8888)
                val w = (THUMB_HEIGHT.toLong() * s.width / s.height).toInt().coerceAtLeast(1)
                out.add(Bitmap.createScaledBitmap(full, w, THUMB_HEIGHT, true).also { if (it !== full) full.recycle() })
            }
        }
        return out
    }

    private fun hashOf(b: Bitmap): Long {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val grey = ByteArray(Grey.SIZE * Grey.SIZE)
        Grey.fromArgb(px, b.width, b.height, grey)
        return Combine.dHash(grey)
    }
}
