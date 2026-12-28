package com.mediacutter.data.anim

import com.mediacutter.domain.AnimFrameRules
import com.mediacutter.domain.AnimOut
import com.mediacutter.domain.AnimPlan
import com.mediacutter.domain.Fade
import com.mediacutter.domain.FramePos
import java.io.OutputStream

/** One GIF a cut reads from. */
class GifInput(val src: ByteSource, val index: GifIndexInfo) : AnimFrameRules {
    override fun selfContained(frame: Int) = index.selfContained(frame)
    override fun keepsCanvas(frame: Int) = index.frames[frame].disposal <= 1
}

/**
 * Writes the kept frames of a GIF cut (todo §13.2). Header, global table and the loop block come
 * from the first source; frames are copied byte for byte where [AnimPlan] allows, the others are
 * composed and written as full frames with their own colour table. Pure Kotlin.
 */
object GifWriter {
    fun plan(inputs: List<GifInput>, frames: List<FramePos>, fades: Map<Int, Fade> = emptyMap()): List<AnimOut> =
        // A frame of another file without its own table would take this file's global one.
        AnimPlan.plan(frames, { inputs[it] }, fades) { _, s, f -> s != 0 && !inputs[s].index.frames[f].localTable }

    fun write(inputs: List<GifInput>, plan: List<AnimOut>, canvases: CanvasSource, out: OutputStream, progress: WriteProgress) {
        val first = inputs[0]
        val w = first.index.width
        val h = first.index.height
        if (inputs.any { it.index.width != w || it.index.height != h }) throw CutException("GIFs of different sizes can't be joined")
        first.src.copyTo(out, 0, first.index.headerEnd)
        first.index.loop?.let { first.src.copyTo(out, it.first, it.last - it.first + 1) }
        val enc = FrameEncoder(w, h)
        // The previous output frame waits: a composed frame with transparent pixels needs a clear
        // canvas under it, so the one before is then rewritten as a full frame that clears it.
        var pending: Pending? = null
        for ((k, o) in plan.withIndex()) {
            if (progress.onFrame(k, plan.size)) throw InterruptedException()
            val input = inputs[o.source]
            if (!o.composed) {
                pending?.write(out, enc)
                pending = Pending(o, input, null, disposal = -1)
                continue
            }
            val before = pending?.takeIf { it.canvas == null }?.let { canvases.canvas(it.out).copyOf() }
            val canvas = canvases.canvas(o).copyOf()
            val p = pending
            if (p != null && canvas.any { it ushr 24 < 128 }) {
                pending = Pending(p.out, p.input, p.canvas ?: before, disposal = 2)
            }
            pending?.write(out, enc)
            pending = Pending(o, input, canvas, disposal = 1)
        }
        pending?.write(out, enc)
        out.write(0x3B)
    }

    /**
     * A looping GIF of [count] full [w]×[h] frames from [frame] (canvas, delay in centiseconds), each
     * with its own colour table. Every frame clears its area afterwards, so transparent pixels
     * never show the frame before. With [lossy], LZW may take a palette colour up to
     * [GifPalette.LOSSY_DISTANCE] away from a pixel when that makes a longer code.
     */
    fun writeFrames(w: Int, h: Int, count: Int, out: OutputStream, progress: WriteProgress, lossy: Boolean = false, frame: (Int) -> Pair<IntArray, Int>) {
        out.write("GIF89a".toByteArray())
        out.write(byteArrayOf((w and 0xFF).toByte(), (w shr 8).toByte(), (h and 0xFF).toByte(), (h shr 8).toByte(), 0, 0, 0))
        // NETSCAPE2.0 application extension: loop forever.
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0))
        val enc = FrameEncoder(w, h, lossy)
        for (k in 0 until count) {
            if (progress.onFrame(k, count)) throw InterruptedException()
            val (canvas, delayCs) = frame(k)
            enc.write(out, canvas, delayCs, disposal = 2)
        }
        out.write(0x3B)
    }

    private class Pending(val out: AnimOut, val input: GifInput, val canvas: IntArray?, val disposal: Int) {
        fun write(o: OutputStream, enc: FrameEncoder) {
            val ref = input.index.frames[out.frame]
            if (canvas == null) {
                input.src.copyTo(o, ref.start, ref.end - ref.start)
            } else {
                val delayCs = if (ref.gce >= 0) input.src.bytes(ref.gce + 4, 2).let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) } else 10
                enc.write(o, canvas, delayCs, disposal)
            }
        }
    }

    /** A full-canvas frame: graphic control extension, descriptor with a local table, LZW data. */
    internal class FrameEncoder(private val w: Int, private val h: Int, private val lossy: Boolean = false) {
        private val indices = ByteArray(w * h)

        fun write(o: OutputStream, canvas: IntArray, delayCs: Int, disposal: Int) {
            val q = GifPalette.build(canvas)
            q.map(canvas, indices)
            val bits = q.bits
            val transparent = q.transparent >= 0
            o.write(byteArrayOf(0x21, 0xF9.toByte(), 4, ((disposal shl 2) or if (transparent) 1 else 0).toByte()))
            u16(o, delayCs)
            o.write(if (transparent) q.transparent else 0)
            o.write(0)
            o.write(0x2C)
            u16(o, 0)
            u16(o, 0)
            u16(o, w)
            u16(o, h)
            o.write(0x80 or (bits - 1))
            for (i in 0 until (1 shl bits)) {
                val c = q.colors.getOrElse(i) { 0 }
                o.write(c shr 16 and 0xFF)
                o.write(c shr 8 and 0xFF)
                o.write(c and 0xFF)
            }
            val minCode = maxOf(2, bits)
            o.write(minCode)
            GifLzw.encode(indices, indices.size, minCode, o, if (lossy) q.near(GifPalette.LOSSY_DISTANCE) else null)
        }

        private fun u16(o: OutputStream, v: Int) {
            o.write(v and 0xFF)
            o.write(v shr 8 and 0xFF)
        }
    }
}

/**
 * A colour table for a composed GIF frame: exact when the canvas has few enough colours, else
 * median cut; one index for transparent pixels (alpha < 128) when there are any.
 */
internal class GifPalette(val colors: IntArray, val transparent: Int, private val exact: HashMap<Int, Int>?) {
    /** Bits per index, 1..8. */
    val bits: Int = run {
        var b = 1
        while ((1 shl b) < colors.size) b++
        b
    }

    fun map(canvas: IntArray, out: ByteArray) {
        val cache = exact ?: HashMap()
        for (i in canvas.indices) {
            val c = canvas[i]
            out[i] = if (c ushr 24 < 128) {
                transparent.toByte()
            } else {
                val rgb = c and 0xFFFFFF
                (cache[rgb] ?: nearest(rgb).also { cache[rgb] = it }).toByte()
            }
        }
    }

    private fun nearest(rgb: Int): Int {
        var best = 0
        var bestD = Int.MAX_VALUE
        for (i in colors.indices) {
            if (i == transparent) continue
            val c = colors[i]
            val dr = (c shr 16 and 0xFF) - (rgb shr 16 and 0xFF)
            val dg = (c shr 8 and 0xFF) - (rgb shr 8 and 0xFF)
            val db = (c and 0xFF) - (rgb and 0xFF)
            val d = dr * dr + dg * dg + db * db
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best
    }

    /** For each index, the other opaque indices at most [distance] away in RGB, nearest first. */
    fun near(distance: Int): Array<IntArray> = Array(colors.size) { i ->
        if (i == transparent) return@Array IntArray(0)
        val c = colors[i]
        colors.indices
            .filter { it != i && it != transparent }
            .map { it to dist2(c, colors[it]) }
            .filter { it.second <= distance * distance }
            .sortedBy { it.second }
            .take(MAX_NEAR)
            .map { it.first }
            .toIntArray()
    }

    private fun dist2(a: Int, b: Int): Int {
        val dr = (a shr 16 and 0xFF) - (b shr 16 and 0xFF)
        val dg = (a shr 8 and 0xFF) - (b shr 8 and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db
    }

    companion object {
        /** Lossy GIF: how far (RGB distance) a pixel may move to another palette colour. */
        const val LOSSY_DISTANCE = 24

        /** Lookups per pixel are tried in this many nearby colours at most. */
        private const val MAX_NEAR = 12

        fun build(canvas: IntArray): GifPalette {
            val counts = HashMap<Int, Int>()
            var hasTransparent = false
            for (c in canvas) {
                if (c ushr 24 < 128) hasTransparent = true else counts.merge(c and 0xFFFFFF, 1, Int::plus)
            }
            val room = if (hasTransparent) 255 else 256
            if (counts.size <= room) {
                val colors = counts.keys.toMutableList()
                val exact = HashMap<Int, Int>()
                colors.forEachIndexed { i, c -> exact[c] = i }
                if (hasTransparent) colors.add(0)
                // At least two entries: a 1-bit table.
                while (colors.size < 2) colors.add(0)
                return GifPalette(colors.toIntArray(), if (hasTransparent) counts.size else -1, exact)
            }
            val colors = medianCut(counts, room).toMutableList()
            if (hasTransparent) colors.add(0)
            return GifPalette(colors.toIntArray(), if (hasTransparent) colors.size - 1 else -1, null)
        }

        /** [n] colours for [counts] (colour → pixels): the box with the widest channel is split at its weighted median. */
        private fun medianCut(counts: Map<Int, Int>, n: Int): List<Int> {
            class Box(val colors: IntArray) {
                var channel = 0
                var range = 0

                init {
                    for (ch in 0..2) {
                        val sh = 16 - 8 * ch
                        var lo = 255
                        var hi = 0
                        for (c in colors) {
                            val v = c shr sh and 0xFF
                            if (v < lo) lo = v
                            if (v > hi) hi = v
                        }
                        if (hi - lo > range) {
                            range = hi - lo
                            channel = ch
                        }
                    }
                }
            }
            val boxes = ArrayList<Box>()
            boxes.add(Box(counts.keys.toIntArray()))
            while (boxes.size < n) {
                val b = boxes.filter { it.colors.size > 1 }.maxByOrNull { it.range } ?: break
                val sh = 16 - 8 * b.channel
                val sorted = b.colors.sortedBy { it shr sh and 0xFF }
                val total = sorted.sumOf { counts.getValue(it).toLong() }
                var acc = 0L
                var cut = 1
                for ((i, c) in sorted.withIndex()) {
                    acc += counts.getValue(c)
                    if (acc * 2 >= total) {
                        cut = (i + 1).coerceIn(1, sorted.size - 1)
                        break
                    }
                }
                boxes.remove(b)
                boxes.add(Box(sorted.subList(0, cut).toIntArray()))
                boxes.add(Box(sorted.subList(cut, sorted.size).toIntArray()))
            }
            return boxes.map { b ->
                var r = 0L
                var g = 0L
                var bl = 0L
                var t = 0L
                for (c in b.colors) {
                    val k = counts.getValue(c).toLong()
                    r += (c shr 16 and 0xFF) * k
                    g += (c shr 8 and 0xFF) * k
                    bl += (c and 0xFF) * k
                    t += k
                }
                ((r / t).toInt() shl 16) or ((g / t).toInt() shl 8) or (bl / t).toInt()
            }
        }
    }
}

/**
 * GIF LZW encoder (variable code size up to 12 bits, clear code when the table is full), into data
 * sub-blocks. With [near] (lossy) a string that doesn't go on with the pixel's index may go on with
 * one of its near indices instead; that pixel then decodes to the near colour.
 */
internal object GifLzw {
    private const val HASH = 8191 // prime above 2 × 4096 entries

    fun encode(pixels: ByteArray, n: Int, minCode: Int, out: OutputStream, near: Array<IntArray>? = null) {
        val clear = 1 shl minCode
        val eoi = clear + 1
        val keys = IntArray(HASH)
        val codes = IntArray(HASH)
        val stamp = IntArray(HASH)
        var gen = 1
        var next = clear + 2
        var size = minCode + 1
        val w = BitWriter(out)
        w.put(clear, size)
        if (n == 0) {
            w.put(eoi, size)
            w.finish()
            return
        }
        var slot = 0
        // The code of [prefix] followed by [c], or -1 with [slot] the free place for it.
        fun find(prefix: Int, c: Int): Int {
            val key = (prefix shl 8) or c
            slot = (key xor (key ushr 13)) % HASH
            while (stamp[slot] == gen) {
                if (keys[slot] == key) return codes[slot]
                slot = if (slot == 0) HASH - 1 else slot - 1
            }
            return -1
        }
        var prefix = pixels[0].toInt() and 0xFF
        for (i in 1 until n) {
            val c = pixels[i].toInt() and 0xFF
            var found = find(prefix, c)
            val free = slot
            if (found < 0 && near != null) {
                for (a in near[c]) {
                    found = find(prefix, a)
                    if (found >= 0) break
                }
            }
            if (found >= 0) {
                prefix = found
                continue
            }
            val key = (prefix shl 8) or c
            size = emit(w, prefix, size, next)
            prefix = c
            if (next < 4096) {
                stamp[free] = gen
                keys[free] = key
                codes[free] = next++
            } else {
                w.put(clear, size)
                gen++
                next = clear + 2
                size = minCode + 1
            }
        }
        size = emit(w, prefix, size, next)
        w.put(eoi, size)
        w.finish()
    }

    /**
     * Writes [code]; the code size grows once the table has 2^size entries. The decoder adds each
     * entry one code later than this encoder, so the check comes after the write (as in `compress`).
     */
    private fun emit(w: BitWriter, code: Int, size: Int, next: Int): Int {
        w.put(code, size)
        return if (next >= (1 shl size) && size < 12) size + 1 else size
    }

    private class BitWriter(private val out: OutputStream) {
        private val block = ByteArray(255)
        private var len = 0
        private var acc = 0L
        private var bits = 0

        fun put(code: Int, size: Int) {
            acc = acc or (code.toLong() shl bits)
            bits += size
            while (bits >= 8) {
                byte((acc and 0xFF).toInt())
                acc = acc ushr 8
                bits -= 8
            }
        }

        private fun byte(b: Int) {
            block[len++] = b.toByte()
            if (len == 255) flushBlock()
        }

        private fun flushBlock() {
            if (len == 0) return
            out.write(len)
            out.write(block, 0, len)
            len = 0
        }

        fun finish() {
            if (bits > 0) byte((acc and 0xFF).toInt())
            bits = 0
            flushBlock()
            out.write(0)
        }
    }
}
