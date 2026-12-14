package com.mediacutter.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.mediacutter.data.anim.ApngAnim
import com.mediacutter.data.anim.ApngInfo
import com.mediacutter.data.anim.FileSource
import com.mediacutter.data.anim.GifCodec
import com.mediacutter.data.anim.GifIndex
import com.mediacutter.data.anim.GifIndexInfo
import com.mediacutter.data.anim.WebpAnim
import com.mediacutter.data.anim.WebpInfo
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

enum class AnimKind(val ext: String) { GIF("gif"), WEBP("webp"), APNG("png") }

/**
 * An animated image for the editor (todo §13.1): size, per-frame delays, and the frames decoding
 * can start at ([starts]: the first frame, and frames that don't depend on the canvas before them).
 */
class AnimInfo(
    val kind: AnimKind,
    val width: Int,
    val height: Int,
    val delaysMs: IntArray,
    val starts: BooleanArray,
    val gif: GifIndexInfo? = null,
    val webp: WebpInfo? = null,
    val apng: ApngInfo? = null,
) {
    val frameCount: Int get() = delaysMs.size

    /** The nearest frame at or before [i] where decoding can start. */
    fun startFor(i: Int): Int {
        var k = i.coerceIn(0, frameCount - 1)
        while (k > 0 && !starts[k]) k--
        return k
    }
}

/** Decodes frames in order into a full-size ARGB [canvas]. */
interface AnimDecoder : Closeable {
    /** The frame [canvas] shows, -1 before the first [next]. */
    val index: Int
    val canvas: IntArray

    /** Decodes the next frame; false at the end. */
    fun next(): Boolean
}

object Anim {
    /** The animated kind of [file] from its first bytes, or null for anything else (a still PNG / WebP too). */
    fun kindOf(file: File): AnimKind? {
        val head = ByteArray(4096)
        val n = try {
            RandomAccessFile(file, "r").use { it.read(head) }
        } catch (e: IOException) {
            return null
        }
        if (n < 21) return null
        val h = head.copyOf(n)
        return when {
            h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte() && h[2] == 'F'.code.toByte() -> AnimKind.GIF
            WebpAnim.isAnimated(h) -> AnimKind.WEBP
            ApngAnim.looksAnimated(h) -> AnimKind.APNG
            else -> null
        }
    }

    /** Reads the frames of [file] without decoding; null when it is a still image. Throws on a broken file. */
    fun info(file: File, isCancelled: () -> Boolean = { false }): AnimInfo? = when (kindOf(file)) {
        AnimKind.GIF -> FileSource(file).use { src ->
            val g = GifIndex.scan(src, isCancelled)
            if (g.frames.size < 2) {
                null
            } else {
                AnimInfo(
                    AnimKind.GIF, g.width, g.height, IntArray(g.frames.size) { g.frames[it].delayMs },
                    BooleanArray(g.frames.size) { it == 0 || (g.selfContained(it) && g.frames[it].disposal != 3) },
                    gif = g,
                )
            }
        }
        AnimKind.WEBP -> WebpAnim.scan(file)?.takeIf { it.frames.size >= 2 }?.let { w ->
            AnimInfo(AnimKind.WEBP, w.width, w.height, IntArray(w.frames.size) { w.frames[it].durationMs }, WebpAnim.keyFrames(w), webp = w)
        }
        AnimKind.APNG -> FileSource(file).use { ApngAnim.scan(it) }?.takeIf { it.frames.size >= 2 }?.let { a ->
            AnimInfo(AnimKind.APNG, a.width, a.height, IntArray(a.frames.size) { a.frames[it].delayMs }, ApngAnim.keyFrames(a), apng = a)
        }
        null -> null
    }

    /** A decoder whose first [AnimDecoder.next] gives frame [AnimInfo.startFor] of [from]. */
    fun open(file: File, info: AnimInfo, from: Int = 0): AnimDecoder {
        val start = info.startFor(from)
        return when (info.kind) {
            AnimKind.GIF -> GifDecoder(file, info, start)
            AnimKind.WEBP -> WebpDecoder(file, info, start)
            AnimKind.APNG -> ApngDecoder(file, info, start)
        }
    }

    private class GifDecoder(file: File, info: AnimInfo, start: Int) : AnimDecoder {
        private val r = GifCodec.FrameReader(file)
        override val canvas: IntArray get() = r.canvas
        override val index: Int get() = r.frames - 1

        init {
            if (start > 0) r.jumpTo(info.gif!!.frames[start].start, start)
        }

        override fun next() = r.next()
        override fun close() = r.close()
    }

    /** Draws frames with the platform decoder on one full-size bitmap. */
    private abstract class BitmapDecoder(info: AnimInfo, start: Int) : AnimDecoder {
        protected val w = info.width
        protected val h = info.height
        protected val bitmap: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        protected val draw = Canvas(bitmap)
        private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        private val over = Paint()
        private val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        override val canvas = IntArray(w * h)
        override var index = start - 1
        protected val count = info.frameCount

        protected fun clearRect(x: Int, y: Int, fw: Int, fh: Int) {
            draw.drawRect(x.toFloat(), y.toFloat(), (x + fw).toFloat(), (y + fh).toFloat(), clear)
        }

        protected fun drawFrame(bytes: ByteArray, x: Int, y: Int, blend: Boolean) {
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("frame ${index + 1} can't be decoded")
            draw.drawBitmap(b, x.toFloat(), y.toFloat(), if (blend) over else replace)
            b.recycle()
        }

        protected fun publish() {
            bitmap.getPixels(canvas, 0, w, 0, 0, w, h)
        }

        override fun close() = bitmap.recycle()
    }

    private class WebpDecoder(file: File, private val info: AnimInfo, start: Int) : BitmapDecoder(info, start) {
        private val raf = RandomAccessFile(file, "r")
        private val frames = info.webp!!.frames
        private var first = true

        override fun next(): Boolean {
            val i = index + 1
            if (i >= count) return false
            val f = frames[i]
            if (first) {
                draw.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                first = false
            } else {
                val p = frames[i - 1]
                if (p.disposeToBackground) clearRect(p.x, p.y, p.width, p.height)
            }
            index = i
            drawFrame(WebpAnim.standalone(raf, f), f.x, f.y, f.blend)
            publish()
            return true
        }

        override fun close() {
            super.close()
            raf.close()
        }
    }

    /** The PNG rules of `ApngAnim.render`, one frame at a time. */
    private class ApngDecoder(file: File, info: AnimInfo, start: Int) : BitmapDecoder(info, start) {
        private val src = FileSource(file)
        private val apng = info.apng!!
        private var saved: Bitmap? = null
        private var first = true

        override fun next(): Boolean {
            val i = index + 1
            if (i >= count) return false
            val f = apng.frames[i]
            if (first) {
                draw.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                first = false
            } else {
                val p = apng.frames[i - 1]
                val dispose = if (i - 1 == 0 && p.dispose == 2) 1 else p.dispose
                when {
                    dispose == 1 -> clearRect(p.x, p.y, p.width, p.height)
                    dispose == 2 -> saved?.let { draw.drawBitmap(it, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }) }
                }
            }
            if (f.dispose == 2 && i > 0) {
                val s = saved ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { saved = it }
                Canvas(s).drawBitmap(bitmap, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) })
            }
            index = i
            drawFrame(ApngAnim.standalone(src, apng, f), f.x, f.y, blend = f.over && i > 0)
            publish()
            return true
        }

        override fun close() {
            super.close()
            saved?.recycle()
            src.close()
        }
    }
}
