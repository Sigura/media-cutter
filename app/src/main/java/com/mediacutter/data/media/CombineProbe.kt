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

/** A file given to *Combine*: what the rules see, its middle frame as a thumbnail and that frame's hash. */
class Probed(val file: File, val input: CombineInput, val thumb: Bitmap?, val hash: Long, val table: FrameTable?, val anim: AnimInfo?)

object CombineProbe {
    private const val THUMB_HEIGHT = 160

    /** Blocking; a file that can't be read becomes an input of no kind, which the rules refuse with its reason. */
    fun probe(file: File, meta: MetaStore, isCancelled: () -> Boolean): Probed {
        val o = Sources.open(file, meta, isCancelled)
        if (o !is Opened.Ok) return Probed(file, CombineInput(file.name, null, 0, 0, 0, 0, bytes = file.length()), null, 0L, null, null)
        val s = o.source
        val t = o.table
        val mid = t.count / 2
        val (input, thumb) = when (s) {
            is Source.Video -> {
                val i = s.info
                CombineInput(
                    file.name, CombineKind.VIDEO, s.width, s.height, t.count, t.endUs,
                    i.mime.removePrefix("video/"), i.bitrate, i.hasAudio, s.size,
                ) to videoThumb(s, t.baseUs + t.timeUs(mid))
            }
            is Source.Animated -> {
                val kind = if (s.info.kind == AnimKind.GIF) CombineKind.GIF else null
                CombineInput(file.name, kind, s.width, s.height, t.count, t.endUs, s.info.kind.ext, 0, false, s.size) to
                    animThumb(s, mid)
            }
        }
        // Without a picture the name still has to differ between files: the path, size and time stand in.
        val hash = thumb?.let { hashOf(it) } ?: ((file.path.hashCode().toLong() shl 32) xor s.size xor s.mtime)
        return Probed(file, input, thumb, hash, t, (s as? Source.Animated)?.info)
    }

    private fun videoThumb(s: Source.Video, us: Long): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(s.path)
            val w = (THUMB_HEIGHT.toLong() * s.width / s.height.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            if (Build.VERSION.SDK_INT >= 27) {
                r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, THUMB_HEIGHT)
            } else {
                r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { b ->
                    Bitmap.createScaledBitmap(b, w, THUMB_HEIGHT, true).also { if (it !== b) b.recycle() }
                }
            }
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "No thumbnail for ${s.path}", e)
            null
        } catch (e: IllegalStateException) {
            Log.w(TAG, "No thumbnail for ${s.path}", e)
            null
        } finally {
            r.release()
        }
    }

    private fun animThumb(s: Source.Animated, frame: Int): Bitmap? {
        if (s.width <= 0 || s.height <= 0) return null
        return Anim.open(s.file, s.info, frame).use { d -> animFrame(s, d, frame) }
    }

    private fun animFrame(s: Source.Animated, d: AnimDecoder, frame: Int): Bitmap? {
        while (d.index < frame) if (!d.next()) return null
        val full = Bitmap.createBitmap(d.canvas, s.width, s.height, Bitmap.Config.ARGB_8888)
        val w = (THUMB_HEIGHT.toLong() * s.width / s.height).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(full, w, THUMB_HEIGHT, true).also { if (it !== full) full.recycle() }
    }

    private fun hashOf(b: Bitmap): Long {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val grey = ByteArray(Grey.SIZE * Grey.SIZE)
        Grey.fromArgb(px, b.width, b.height, grey)
        return Combine.dHash(grey)
    }
}
