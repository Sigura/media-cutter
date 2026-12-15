package com.mediacutter.data.anim

import com.mediacutter.domain.AnimFrameRules
import com.mediacutter.domain.AnimOut
import com.mediacutter.domain.AnimPlan
import com.mediacutter.domain.Fade
import com.mediacutter.domain.FramePos
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/** One animated WebP a cut reads from. */
class WebpInput(val src: ByteSource, val info: WebpInfo) : AnimFrameRules {
    override fun selfContained(frame: Int) = info.frames[frame].let { it.covers(info.width, info.height) && (!it.hasAlpha || !it.blend) }
    override fun keepsCanvas(frame: Int) = !info.frames[frame].disposeToBackground
}

/** A canvas as a standalone still WebP file (lossless where the platform can). */
fun interface WebpEncoder {
    fun encode(canvas: IntArray, width: Int, height: Int): ByteArray
}

/**
 * Writes the kept frames of an animated WebP cut (todo §13.2): `VP8X` (flags from the first
 * source), `ICCP` and `ANIM` copied, kept `ANMF` chunks copied whole, composed frames as
 * full-canvas `ANMF` without blending whose bitstream chunks come from [WebpEncoder]; `EXIF` and
 * `XMP ` after the frames. The container is pure Kotlin.
 */
object WebpWriter {
    fun plan(inputs: List<WebpInput>, frames: List<FramePos>, fades: Map<Int, Fade> = emptyMap()): List<AnimOut> =
        AnimPlan.plan(frames, { inputs[it] }, fades)

    fun write(inputs: List<WebpInput>, plan: List<AnimOut>, canvases: CanvasSource, encoder: WebpEncoder, out: File, progress: WriteProgress) {
        val first = inputs[0]
        val w = first.info.width
        val h = first.info.height
        if (inputs.any { it.info.width != w || it.info.height != h }) throw CutException("WebPs of different sizes can't be joined")
        val top = chunks(first.src, 12, first.src.size)
        val vp8x = top.firstOrNull { it.id == "VP8X" } ?: throw CutException("Not an animated WebP")
        val vp8xData = first.src.bytes(vp8x.pos + 8, 10)
        var alpha = vp8xData[0].toInt() and 0x10 != 0
        FileOutputStream(out).use { fos ->
            val o = BufferedOutputStream(fos, 256 * 1024)
            o.write(ByteArray(12)) // RIFF header, written at the end
            o.write(header("VP8X", 10))
            o.write(vp8xData)
            for (id in listOf("ICCP", "ANIM")) top.firstOrNull { it.id == id }?.let { copyChunk(first.src, it, o) }
            for ((k, a) in plan.withIndex()) {
                if (progress.onFrame(k, plan.size)) throw InterruptedException()
                val input = inputs[a.source]
                val f = input.info.frames[a.frame]
                if (!a.composed) {
                    alpha = alpha || f.hasAlpha
                    copyChunk(input.src, Chunk("ANMF", f.dataOffset - 24, 16L + f.dataSize), o)
                    continue
                }
                val canvas = canvases.canvas(a)
                val still = encoder.encode(canvas, w, h)
                val bits = chunks(ArraySource(still), 12, still.size.toLong()).filter { it.id == "ALPH" || it.id == "VP8 " || it.id == "VP8L" }
                if (bits.isEmpty()) throw CutException("The WebP encoder gave no image")
                if (canvas.any { it ushr 24 != 255 }) alpha = true
                val body = 16 + bits.sumOf { 8 + it.size + (it.size and 1) }
                o.write(header("ANMF", body.toLong()))
                val anmf = ByteArray(16)
                le24(anmf, 6, w - 1)
                le24(anmf, 9, h - 1)
                le24(anmf, 12, f.durationMs)
                anmf[15] = 0x02 // do not blend, do not dispose
                o.write(anmf)
                for (c in bits) copyChunk(ArraySource(still), c, o)
            }
            for (id in listOf("EXIF", "XMP ")) top.firstOrNull { it.id == id }?.let { copyChunk(first.src, it, o) }
            o.flush()
        }
        RandomAccessFile(out, "rw").use { f ->
            val riff = ByteArray(12)
            "RIFF".toByteArray(Charsets.ISO_8859_1).copyInto(riff, 0)
            le32(riff, 4, f.length() - 8)
            "WEBP".toByteArray(Charsets.ISO_8859_1).copyInto(riff, 8)
            f.seek(0)
            f.write(riff)
            if (alpha) {
                f.seek(20)
                f.write((vp8xData[0].toInt() or 0x10) and 0xFF)
            }
        }
    }

    private class Chunk(val id: String, val pos: Long, val size: Long)

    private fun chunks(src: ByteSource, from: Long, end: Long): List<Chunk> {
        val out = ArrayList<Chunk>()
        var pos = from
        val h = ByteArray(8)
        while (pos + 8 <= end && src.read(pos, h) == 8) {
            val size = le32(h, 4)
            if (pos + 8 + size > end) break
            out.add(Chunk(String(h, 0, 4, Charsets.ISO_8859_1), pos, size))
            pos += 8 + size + (size and 1)
        }
        return out
    }

    /** The chunk with its header and padding. */
    private fun copyChunk(src: ByteSource, c: Chunk, o: OutputStream) {
        o.write(header(c.id, c.size))
        src.copyTo(o, c.pos + 8, c.size)
        if (c.size and 1 == 1L) o.write(0)
    }

    private fun header(id: String, size: Long): ByteArray {
        val b = ByteArray(8)
        id.toByteArray(Charsets.ISO_8859_1).copyInto(b, 0)
        le32(b, 4, size)
        return b
    }

    private fun le24(b: ByteArray, o: Int, v: Int) {
        b[o] = v.toByte()
        b[o + 1] = (v shr 8).toByte()
        b[o + 2] = (v shr 16).toByte()
    }

    private fun le32(b: ByteArray, o: Int, v: Long) {
        le24(b, o, v.toInt())
        b[o + 3] = (v shr 24).toByte()
    }

    private fun le32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)
}
