package com.mediacutter.data.anim

import com.mediacutter.domain.AnimFrameRules
import com.mediacutter.domain.AnimOut
import com.mediacutter.domain.AnimPlan
import com.mediacutter.domain.Fade
import com.mediacutter.domain.FramePos
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** One APNG a cut reads from. */
class ApngInput(val src: ByteSource, val info: ApngInfo) : AnimFrameRules {
    override fun selfContained(frame: Int) = info.frames[frame].let { it.covers(info.width, info.height) && !it.over }
    override fun keepsCanvas(frame: Int) = info.frames[frame].dispose == 0
}

/**
 * Writes the kept frames of an APNG cut (todo §13.2): signature, `IHDR` and the shared chunks
 * copied, a new `acTL`, then each frame's `fcTL` and data renumbered; the first output frame's
 * data is the `IDAT`. Composed frames are encoded in the source's colour type. Pure Kotlin.
 */
object ApngWriter {
    fun plan(inputs: List<ApngInput>, frames: List<FramePos>, fades: Map<Int, Fade> = emptyMap()): List<AnimOut> {
        val w = inputs[0].info.width
        val h = inputs[0].info.height
        // The default image (the first frame) has to be the size of the canvas.
        return AnimPlan.plan(frames, { inputs[it] }, fades) { k, s, f -> k == 0 && !inputs[s].info.frames[f].covers(w, h) }
    }

    fun write(inputs: List<ApngInput>, plan: List<AnimOut>, canvases: CanvasSource, out: OutputStream, progress: WriteProgress) {
        val first = inputs[0]
        val info = first.info
        val shared = sharedChunks(first)
        for (i in inputs.drop(1)) {
            if (!i.info.ihdr.contentEquals(info.ihdr) || !sameChunks(sharedChunks(i), shared)) {
                throw CutException("An APNG can only be joined with one of the same size and colour format")
            }
        }
        out.write(ApngAnim.SIGNATURE)
        ApngAnim.chunk(out, "IHDR", info.ihdr)
        ApngAnim.chunk(out, "acTL", be32(plan.size) + be32(info.plays))
        for ((type, data) in shared) ApngAnim.chunk(out, type, data)
        val encoder by lazy { PngEncoder(info.ihdr, shared.firstOrNull { it.first == "PLTE" }?.second, shared.firstOrNull { it.first == "tRNS" }?.second) }
        var seq = 0
        for ((k, o) in plan.withIndex()) {
            if (progress.onFrame(k, plan.size)) throw InterruptedException()
            val input = inputs[o.source]
            val f = input.info.frames[o.frame]
            val control = if (f.controlAt >= 0) input.src.bytes(f.controlAt, 26) else defaultControl(f)
            val payloads: List<ByteArray>
            if (o.composed) {
                // Full canvas, blend source, dispose none; the delay stays the source's.
                control.fill(0, 4, 20)
                control.put32(4, info.width)
                control.put32(8, info.height)
                control[24] = 0
                control[25] = 0
                payloads = listOf(encoder.encode(canvases.canvas(o), info.width, info.height))
            } else {
                payloads = f.data.map { d ->
                    val b = input.src.bytes(d.offset, d.length)
                    if (d.type == "fdAT") b.copyOfRange(4, b.size) else b
                }
            }
            control.put32(0, seq++)
            ApngAnim.chunk(out, "fcTL", control)
            for (p in payloads) {
                if (k == 0) ApngAnim.chunk(out, "IDAT", p) else ApngAnim.chunk(out, "fdAT", be32(seq++) + p)
            }
        }
        ApngAnim.chunk(out, "IEND", ByteArray(0))
    }

    private fun sharedChunks(i: ApngInput) = i.info.shared.map { it.type to i.src.bytes(it.offset, it.length) }

    private fun sameChunks(a: List<Pair<String, ByteArray>>, b: List<Pair<String, ByteArray>>) =
        a.size == b.size && a.indices.all { a[it].first == b[it].first && a[it].second.contentEquals(b[it].second) }

    private fun defaultControl(f: ApngFrame): ByteArray {
        val c = ByteArray(26)
        c.put32(4, f.width)
        c.put32(8, f.height)
        c.put32(12, f.x)
        c.put32(16, f.y)
        c[20] = (f.delayMs shr 8).toByte()
        c[21] = f.delayMs.toByte()
        c[22] = (1000 shr 8).toByte()
        c[23] = (1000 and 0xFF).toByte()
        c[24] = f.dispose.toByte()
        c[25] = if (f.over) 1 else 0
        return c
    }

    private fun be32(v: Int) = ByteArray(4).also { it.put32(0, v) }

    private fun ByteArray.put32(o: Int, v: Int) {
        this[o] = (v ushr 24).toByte()
        this[o + 1] = (v ushr 16).toByte()
        this[o + 2] = (v ushr 8).toByte()
        this[o + 3] = v.toByte()
    }
}

/**
 * Encodes a canvas as the zlib image data of a PNG with the colour type of [ihdr] (8-bit samples,
 * not interlaced): RGBA, RGB, grey, grey + alpha, or palette through [plte] / [trns]. Fully
 * transparent pixels of a type without alpha take the `tRNS` colour. Rows get the filter with
 * the smallest sum of absolute values, as libpng does.
 */
internal class PngEncoder(ihdr: ByteArray, private val plte: ByteArray?, private val trns: ByteArray?) {
    private val type = ihdr[9].toInt()
    private val channels = when (type) {
        0, 3 -> 1
        4 -> 2
        2 -> 3
        6 -> 4
        else -> throw CutException("Unknown PNG colour type $type")
    }
    private val paletteCache = HashMap<Int, Int>()

    init {
        if (ihdr[8].toInt() != 8 || ihdr[12].toInt() != 0) {
            throw CutException("This APNG (not 8 bits per sample, or interlaced) can't be cut at this frame without loss")
        }
        if (type == 3 && plte == null) throw CutException("This APNG has no palette")
    }

    fun encode(canvas: IntArray, w: Int, h: Int): ByteArray {
        val stride = w * channels
        var prior = ByteArray(stride)
        var row = ByteArray(stride)
        val filtered = Array(5) { ByteArray(stride) }
        val bytes = ByteArrayOutputStream()
        DeflaterOutputStream(bytes, Deflater(Deflater.DEFAULT_COMPRESSION)).use { z ->
            for (y in 0 until h) {
                for (x in 0 until w) put(canvas[y * w + x], row, x * channels)
                var best = 0
                var bestSum = Long.MAX_VALUE
                for (f in 0..4) {
                    val sum = filter(f, row, prior, filtered[f])
                    if (sum < bestSum) {
                        bestSum = sum
                        best = f
                    }
                }
                z.write(best)
                z.write(filtered[best])
                val t = prior
                prior = row
                row = t
            }
        }
        return bytes.toByteArray()
    }

    private fun put(argb: Int, out: ByteArray, o: Int) {
        val a = argb ushr 24
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        when (type) {
            6 -> {
                out[o] = r.toByte()
                out[o + 1] = g.toByte()
                out[o + 2] = b.toByte()
                out[o + 3] = a.toByte()
            }
            4 -> {
                out[o] = grey(r, g, b).toByte()
                out[o + 1] = a.toByte()
            }
            2 -> if (a < 128) {
                val t = trns ?: throw noAlpha()
                out[o] = t[1]
                out[o + 1] = t[3]
                out[o + 2] = t[5]
            } else {
                out[o] = r.toByte()
                out[o + 1] = g.toByte()
                out[o + 2] = b.toByte()
            }
            0 -> out[o] = if (a < 128) (trns ?: throw noAlpha())[1] else grey(r, g, b).toByte()
            3 -> out[o] = paletteIndex(argb).toByte()
        }
    }

    private fun noAlpha() = CutException("This APNG has no transparency, but the frame after a cut has transparent pixels")

    private fun grey(r: Int, g: Int, b: Int) = (r * 299 + g * 587 + b * 114 + 500) / 1000

    /** The palette entry nearest to [argb], alpha included (exact for frames drawn from this palette). */
    private fun paletteIndex(argb: Int): Int = paletteCache.getOrPut(if (argb ushr 24 == 0) 0 else argb) {
        val p = plte!!
        val n = p.size / 3
        var best = 0
        var bestD = Long.MAX_VALUE
        for (i in 0 until n) {
            val pa = trns?.getOrNull(i)?.toInt()?.and(0xFF) ?: 255
            val da = (argb ushr 24) - pa
            // Every fully transparent pixel is the same, whatever its colour channels hold.
            val d = if (argb ushr 24 == 0 && pa == 0) {
                0L
            } else {
                val dr = (argb shr 16 and 0xFF) - (p[i * 3].toInt() and 0xFF)
                val dg = (argb shr 8 and 0xFF) - (p[i * 3 + 1].toInt() and 0xFF)
                val db = (argb and 0xFF) - (p[i * 3 + 2].toInt() and 0xFF)
                (dr * dr + dg * dg + db * db + 4 * da * da).toLong()
            }
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        best
    }

    /** PNG filter [f] of [row] into [out]; returns the sum of absolute values (as signed bytes). */
    private fun filter(f: Int, row: ByteArray, prior: ByteArray, out: ByteArray): Long {
        val bpp = channels
        var sum = 0L
        for (i in row.indices) {
            val x = row[i].toInt() and 0xFF
            val a = if (i >= bpp) row[i - bpp].toInt() and 0xFF else 0
            val b = prior[i].toInt() and 0xFF
            val c = if (i >= bpp) prior[i - bpp].toInt() and 0xFF else 0
            val v = when (f) {
                0 -> x
                1 -> x - a
                2 -> x - b
                3 -> x - (a + b) / 2
                else -> x - paeth(a, b, c)
            }
            out[i] = v.toByte()
            sum += kotlin.math.abs(out[i].toInt())
        }
        return sum
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = kotlin.math.abs(p - a)
        val pb = kotlin.math.abs(p - b)
        val pc = kotlin.math.abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }
}
