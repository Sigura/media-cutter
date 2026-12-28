package com.mediacutter.data

import com.mediacutter.data.anim.ApngAnim
import com.mediacutter.data.anim.ApngFrame
import com.mediacutter.data.anim.ApngInfo
import com.mediacutter.data.anim.ApngInput
import com.mediacutter.data.anim.ApngWriter
import com.mediacutter.data.anim.ArraySource
import com.mediacutter.data.anim.CanvasSource
import com.mediacutter.data.anim.CutException
import com.mediacutter.data.anim.FileSource
import com.mediacutter.data.anim.FrameOps
import com.mediacutter.data.anim.GifCodec
import com.mediacutter.data.anim.GifIndex
import com.mediacutter.data.anim.GifInput
import com.mediacutter.data.anim.GifLzw
import com.mediacutter.data.anim.GifPalette
import com.mediacutter.data.anim.GifWriter
import com.mediacutter.data.anim.PngEncoder
import com.mediacutter.data.anim.WebpAnim
import com.mediacutter.data.anim.WebpEncoder
import com.mediacutter.data.anim.WebpInput
import com.mediacutter.data.anim.WebpWriter
import com.mediacutter.domain.FramePos
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import kotlin.random.Random

/** Round trips of the animated writers (todo §13.2): every kept frame looks as it did in the source. */
class AnimWritersTest {
    /**
     * The JDK's ImageIO decoders as an independent check of our encoders. Gradle compiles unit tests
     * against android.jar, which has no javax.imageio, so it is reached by reflection; the tests run
     * on a desktop JVM, where it exists.
     */
    private class JdkImage(bytes: ByteArray) {
        private val img: Any = Class.forName("javax.imageio.ImageIO")
            .getMethod("read", java.io.InputStream::class.java)
            .invoke(null, ByteArrayInputStream(bytes)) ?: error("ImageIO can't read it")
        private val image = Class.forName("java.awt.image.BufferedImage")
        private val rasterClass = Class.forName("java.awt.image.Raster")
        private val raster: Any = image.getMethod("getRaster").invoke(img)

        fun rgb(w: Int, h: Int): IntArray = image
            .getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
            .invoke(img, 0, 0, w, h, null, 0, w) as IntArray

        val bands: Int get() = rasterClass.getMethod("getNumBands").invoke(raster) as Int

        fun samples(w: Int, h: Int): IntArray = rasterClass
            .getMethod("getPixels", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java)
            .invoke(raster, 0, 0, w, h, null) as IntArray
    }

    private val noProgress = com.mediacutter.data.anim.WriteProgress { _, _ -> false }

    private fun tmp(bytes: ByteArray, ext: String): File = File.createTempFile("cut-test", ".$ext").apply {
        deleteOnExit()
        writeBytes(bytes)
    }

    /** Transparent pixels compare equal whatever their colour. */
    private fun norm(c: IntArray) = IntArray(c.size) { if (c[it] ushr 24 < 128) 0 else c[it] or (0xFF shl 24) }

    /** Every subset of [n] frames in order, and a few reorders. */
    private fun cuts(n: Int): List<List<Int>> {
        val out = ArrayList<List<Int>>()
        for (mask in 1 until (1 shl n)) out.add((0 until n).filter { mask and (1 shl it) != 0 })
        out.add(listOf(3, 4, 0, 1))
        out.add(listOf(5, 2, 1))
        return out
    }

    // ------------------------------------------------------------------ GIF

    private class GF(val x: Int, val y: Int, val w: Int, val h: Int, val disposal: Int, val transparent: Boolean, val delayCs: Int, val fill: (Int, Int) -> Int)

    private val palette = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF)

    /** A GIF with a 4-colour global table; index 3 is transparent in frames that say so. */
    private fun gif(w: Int, h: Int, frames: List<GF>): ByteArray {
        val o = ByteArrayOutputStream()
        fun u16(v: Int) {
            o.write(v and 0xff)
            o.write(v shr 8)
        }
        o.write("GIF89a".toByteArray())
        u16(w)
        u16(h)
        o.write(0x81)
        o.write(0)
        o.write(0)
        for (c in palette) {
            o.write(c shr 16 and 0xff)
            o.write(c shr 8 and 0xff)
            o.write(c and 0xff)
        }
        o.write(byteArrayOf(0x21, 0xFF.toByte(), 11) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0))
        for (f in frames) {
            o.write(byteArrayOf(0x21, 0xF9.toByte(), 4, ((f.disposal shl 2) or if (f.transparent) 1 else 0).toByte()))
            u16(f.delayCs)
            o.write(3)
            o.write(0)
            o.write(0x2C)
            u16(f.x); u16(f.y); u16(f.w); u16(f.h)
            o.write(0)
            o.write(2)
            val px = ByteArray(f.w * f.h) { f.fill(it % f.w, it / f.w).toByte() }
            GifLzw.encode(px, px.size, 2, o)
        }
        o.write(0x3B)
        return o.toByteArray()
    }

    /** All composed frames of a GIF with their delays, through the app's decoder. */
    private fun gifFrames(file: File): Pair<List<IntArray>, List<Int>> {
        val canvases = ArrayList<IntArray>()
        val delays = ArrayList<Int>()
        GifCodec.FrameReader(file).use { r ->
            while (r.next()) {
                canvases.add(norm(r.canvas))
                delays.add(r.delayMs)
            }
        }
        return canvases to delays
    }

    private val gifSource = listOf(
        GF(0, 0, 8, 6, 1, false, 10) { x, y -> (x + y) % 3 },
        GF(2, 1, 3, 3, 1, true, 20) { x, _ -> if (x == 1) 3 else 2 },
        GF(1, 2, 4, 2, 2, true, 30) { x, _ -> if (x == 0) 3 else 1 },
        GF(0, 0, 5, 4, 3, false, 40) { _, _ -> 3 xor 3 },
        GF(4, 3, 4, 3, 1, true, 50) { x, y -> if ((x + y) % 2 == 0) 3 else 2 },
        GF(0, 0, 8, 6, 1, false, 60) { x, _ -> x % 4 % 3 },
        GF(3, 0, 2, 6, 2, false, 70) { _, y -> y % 3 },
    )

    @Test fun gifCutsLookLikeTheSource() {
        val bytes = gif(8, 6, gifSource)
        val file = tmp(bytes, "gif")
        val (canvases, delays) = gifFrames(file)
        assertEquals(gifSource.size, canvases.size)
        val input = GifInput(ArraySource(bytes), GifIndex.scan(ArraySource(bytes)))
        for (keep in cuts(gifSource.size)) {
            val frames = keep.map { FramePos(0, it) }
            val plan = GifWriter.plan(listOf(input), frames)
            val out = ByteArrayOutputStream()
            GifWriter.write(listOf(input), plan, { _, f -> canvases[f] }, out, noProgress)
            val (got, gotDelays) = gifFrames(tmp(out.toByteArray(), "gif"))
            assertEquals("frames of $keep", keep.size, got.size)
            for ((k, f) in keep.withIndex()) {
                assertArrayEquals("frame $k (source $f) of $keep", canvases[f], got[k])
                assertEquals(delays[f], gotDelays[k])
            }
        }
    }

    @Test fun gifOfComposedFramesReadsBack() {
        val (canvases, _) = gifFrames(tmp(gif(8, 6, gifSource), "gif"))
        val out = ByteArrayOutputStream()
        GifWriter.writeFrames(8, 6, canvases.size, out, noProgress) { k -> canvases[k] to (k + 2) }
        val (got, gotDelays) = gifFrames(tmp(out.toByteArray(), "gif"))
        assertEquals(canvases.size, got.size)
        for (k in canvases.indices) {
            assertArrayEquals("frame $k", canvases[k], got[k])
            assertEquals((k + 2) * 10, gotDelays[k])
        }
    }

    @Test fun lossyGifIsSmallerAndStaysNearTheExactColours() {
        val rnd = Random(3)
        val w = 120
        val h = 80
        // A gradient with noise: many colours, short LZW strings when exact.
        val canvas = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            fun ch(v: Int) = (v + rnd.nextInt(-12, 13)).coerceIn(0, 255)
            (0xFF shl 24) or (ch(x * 2) shl 16) or (ch(y * 3) shl 8) or ch(128)
        }
        fun encode(lossy: Boolean) = ByteArrayOutputStream().also { o ->
            GifWriter.writeFrames(w, h, 1, o, noProgress, lossy) { canvas to 10 }
        }.toByteArray()
        val exact = encode(false)
        val lossy = encode(true)
        assertTrue("lossy ${lossy.size} B < exact ${exact.size} B", lossy.size < exact.size)
        val a = gifFrames(tmp(exact, "gif")).first[0]
        val b = gifFrames(tmp(lossy, "gif")).first[0]
        val limit = GifPalette.LOSSY_DISTANCE
        for (i in a.indices) {
            val dr = (a[i] shr 16 and 0xFF) - (b[i] shr 16 and 0xFF)
            val dg = (a[i] shr 8 and 0xFF) - (b[i] shr 8 and 0xFF)
            val db = (a[i] and 0xFF) - (b[i] and 0xFF)
            assertTrue("pixel $i", dr * dr + dg * dg + db * db <= limit * limit)
        }
    }

    @Test fun gifUncutIsCopiedByteForByte() {
        val bytes = gif(8, 6, gifSource)
        val input = GifInput(ArraySource(bytes), GifIndex.scan(ArraySource(bytes)))
        val plan = GifWriter.plan(listOf(input), gifSource.indices.map { FramePos(0, it) })
        val out = ByteArrayOutputStream()
        GifWriter.write(listOf(input), plan, { _, _ -> error("nothing to compose") }, out, noProgress)
        assertArrayEquals(bytes, out.toByteArray())
    }

    /** A composed frame through our LZW encoder and palette, read by the JDK's GIF decoder and by ours. */
    private fun singleFrame(w: Int, h: Int, canvas: IntArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("GIF89a".toByteArray())
        o.write(byteArrayOf(w.toByte(), (w shr 8).toByte(), h.toByte(), (h shr 8).toByte(), 0, 0, 0))
        GifWriter.FrameEncoder(w, h).write(o, canvas, 10, 1)
        o.write(0x3B)
        return o.toByteArray()
    }

    @Test fun lzwAndPaletteMatchTheJdkDecoder() {
        val rnd = Random(7)
        val w = 300
        val h = 200
        // Few colours (exact table, long runs) and noise (median cut, table resets every ~4000 codes).
        val few = IntArray(w * h) { if (it % 7 == 0) 0 else (0xFF shl 24) or (it / 97 % 5 * 0x203040) }
        val noise = IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0x1000000) }
        for (canvas in listOf(few, noise)) {
            val bytes = singleFrame(w, h, canvas)
            val jdk = norm(JdkImage(bytes).rgb(w, h))
            val ours = gifFrames(tmp(bytes, "gif")).first.single()
            assertArrayEquals(jdk, ours)
            if (canvas === few) assertArrayEquals(norm(canvas), ours)
        }
    }

    // ------------------------------------------------------------------ APNG

    private class AF(val x: Int, val y: Int, val w: Int, val h: Int, val dispose: Int, val over: Boolean, val delayNum: Int, val fill: (Int, Int) -> Int)

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun chunk(o: ByteArrayOutputStream, type: String, data: ByteArray) {
        o.write(be32(data.size))
        val t = type.toByteArray(Charsets.ISO_8859_1)
        o.write(t)
        o.write(data)
        o.write(be32(CRC32().apply { update(t); update(data) }.value.toInt()))
    }

    private fun ihdr(w: Int, h: Int, type: Int) = be32(w) + be32(h) + byteArrayOf(8, type.toByte(), 0, 0, 0)

    private fun apng(w: Int, h: Int, frames: List<AF>, plays: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(ApngAnim.SIGNATURE)
        chunk(o, "IHDR", ihdr(w, h, 6))
        chunk(o, "acTL", be32(frames.size) + be32(plays))
        var seq = 0
        for ((k, f) in frames.withIndex()) {
            chunk(
                o, "fcTL",
                be32(seq++) + be32(f.w) + be32(f.h) + be32(f.x) + be32(f.y) +
                    byteArrayOf((f.delayNum shr 8).toByte(), f.delayNum.toByte(), 0, 30, f.dispose.toByte(), if (f.over) 1 else 0),
            )
            val px = IntArray(f.w * f.h) { f.fill(it % f.w, it / f.w) }
            val data = PngEncoder(ihdr(f.w, f.h, 6), null, null).encode(px, f.w, f.h)
            if (k == 0) chunk(o, "IDAT", data) else chunk(o, "fdAT", be32(seq++) + data)
        }
        chunk(o, "IEND", ByteArray(0))
        return o.toByteArray()
    }

    /** All frames of an APNG composed by the PNG rules; each frame decoded by the JDK. */
    private fun apngFrames(bytes: ByteArray): Pair<ApngInfo, List<IntArray>> {
        val src = ArraySource(bytes)
        val info = ApngAnim.scan(src)!!
        val w = info.width
        val canvas = IntArray(w * info.height)
        var saved = IntArray(0)
        val out = ArrayList<IntArray>()
        ApngAnim.render(info, IntArray(info.frames.size) { it }, object : FrameOps {
            override fun reset() = canvas.fill(0)
            override fun clear(x: Int, y: Int, w0: Int, h: Int) {
                for (yy in y until y + h) canvas.fill(0, yy * w + x, yy * w + x + w0)
            }
            override fun save() {
                saved = canvas.copyOf()
            }
            override fun restore() {
                saved.copyInto(canvas)
            }
            override fun draw(index: Int, frame: ApngFrame, replace: Boolean) {
                val px = JdkImage(ApngAnim.standalone(src, info, frame)).rgb(frame.width, frame.height)
                for (yy in 0 until frame.height) for (xx in 0 until frame.width) {
                    val p = px[yy * frame.width + xx]
                    val at = (frame.y + yy) * w + frame.x + xx
                    if (replace || p ushr 24 == 255) canvas[at] = p else if (p ushr 24 != 0) error("only 0 / 255 alpha in tests")
                }
            }
            override fun emit(index: Int) {
                out.add(norm(canvas))
            }
        })
        return info to out
    }

    private val apngSource = listOf(
        AF(0, 0, 8, 6, 0, false, 1) { x, y -> if (x < 2) 0 else (0xFF shl 24) or (x * 30 shl 16) or (y * 40) },
        AF(2, 1, 3, 3, 0, true, 2) { x, _ -> if (x == 1) 0 else 0xFF00FF00.toInt() },
        AF(1, 2, 4, 2, 1, true, 3) { x, _ -> if (x == 0) 0 else 0xFF0000FF.toInt() },
        AF(0, 0, 5, 4, 2, false, 4) { _, _ -> 0xFFFFFFFF.toInt() },
        AF(4, 3, 4, 3, 0, true, 5) { x, y -> if ((x + y) % 2 == 0) 0 else 0xFF123456.toInt() },
        AF(0, 0, 8, 6, 0, false, 6) { x, _ -> 0xFF000000.toInt() or (x * 0x1F0000) },
        AF(3, 0, 2, 6, 1, false, 7) { _, y -> 0xFF00FFFF.toInt() - y },
    )

    @Test fun apngCutsLookLikeTheSource() {
        val bytes = apng(8, 6, apngSource, plays = 3)
        val (info, canvases) = apngFrames(bytes)
        assertEquals(apngSource.size, canvases.size)
        val input = ApngInput(ArraySource(bytes), info)
        for (keep in cuts(apngSource.size)) {
            val plan = ApngWriter.plan(listOf(input), keep.map { FramePos(0, it) })
            val out = ByteArrayOutputStream()
            ApngWriter.write(listOf(input), plan, { _, f -> canvases[f] }, out, noProgress)
            val (gotInfo, got) = apngFrames(out.toByteArray())
            assertEquals("frames of $keep", keep.size, got.size)
            assertEquals(3, gotInfo.plays)
            for ((k, f) in keep.withIndex()) {
                assertArrayEquals("frame $k (source $f) of $keep", canvases[f], got[k])
                assertEquals(info.frames[f].delayMs, gotInfo.frames[k].delayMs)
            }
        }
    }

    @Test fun pngEncoderColourTypes() {
        val w = 5
        val h = 4
        val plte = byteArrayOf(0, 0, 0, -1, 0, 0, 0, -1, 0, 0, 0, -1)
        val trns = byteArrayOf(-1, -1, -1, 0)
        val pal = IntArray(w * h) { listOf(0xFF000000.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0)[it % 4] }
        val grey = IntArray(w * h) { (0xFF shl 24) or (it * 12 * 0x010101) }
        val rgb = IntArray(w * h) { (0xFF shl 24) or (it * 0x0B0D11) }
        for ((type, canvas) in listOf(3 to pal, 0 to grey, 2 to rgb, 4 to grey, 6 to pal)) {
            val o = ByteArrayOutputStream()
            o.write(ApngAnim.SIGNATURE)
            chunk(o, "IHDR", ihdr(w, h, type))
            if (type == 3) {
                chunk(o, "PLTE", plte)
                chunk(o, "tRNS", trns)
            }
            chunk(o, "IDAT", PngEncoder(ihdr(w, h, type), if (type == 3) plte else null, if (type == 3) trns else null).encode(canvas, w, h))
            chunk(o, "IEND", ByteArray(0))
            val img = JdkImage(o.toByteArray())
            if (type == 0 || type == 4) {
                // The JDK reads grey PNGs as linear grey and getRGB converts to sRGB: compare the samples.
                val bands = img.bands
                val samples = img.samples(w, h)
                assertArrayEquals("colour type $type", IntArray(w * h) { canvas[it] and 0xFF }, IntArray(w * h) { samples[it * bands] })
            } else {
                assertArrayEquals("colour type $type", norm(canvas), norm(img.rgb(w, h)))
            }
        }
    }

    @Test fun apngThatNeedsLossSaysSo() {
        val sixteen = be32(4) + be32(4) + byteArrayOf(16, 6, 0, 0, 0)
        assertThrows(CutException::class.java) { PngEncoder(sixteen, null, null) }
        val rgbNoTrns = PngEncoder(ihdr(2, 1, 2), null, null)
        assertThrows(CutException::class.java) { rgbNoTrns.encode(intArrayOf(0, -1), 2, 1) }
    }

    // ------------------------------------------------------------------ WebP

    private fun le(v: Long, n: Int) = ByteArray(n) { (v shr (8 * it)).toByte() }

    private fun webpChunk(id: String, body: ByteArray): ByteArray {
        val pad = if (body.size % 2 == 1) byteArrayOf(0) else ByteArray(0)
        return id.toByteArray(Charsets.ISO_8859_1) + le(body.size.toLong(), 4) + body + pad
    }

    /** A VP8L chunk standing for a w×h image; [tag] makes each frame's bytes unique. */
    private fun vp8l(w: Int, h: Int, alpha: Boolean, tag: Int): ByteArray {
        val bits = (w - 1).toLong() or ((h - 1).toLong() shl 14) or ((if (alpha) 1L else 0L) shl 28)
        return webpChunk("VP8L", byteArrayOf(0x2f) + le(bits, 4) + byteArrayOf(tag.toByte(), 1, 2))
    }

    private class WF(val x: Int, val y: Int, val w: Int, val h: Int, val alpha: Boolean, val blend: Boolean, val dispose: Boolean, val ms: Int)

    private fun webp(w: Int, h: Int, frames: List<WF>): ByteArray {
        var body = webpChunk("VP8X", byteArrayOf(0x0A, 0, 0, 0) + le(w - 1L, 3) + le(h - 1L, 3))
        body += webpChunk("ANIM", le(0xFF102030, 4) + le(2, 2))
        for ((i, f) in frames.withIndex()) {
            val flags = (if (f.blend) 0 else 2) or (if (f.dispose) 1 else 0)
            body += webpChunk(
                "ANMF",
                le(f.x / 2L, 3) + le(f.y / 2L, 3) + le(f.w - 1L, 3) + le(f.h - 1L, 3) + le(f.ms.toLong(), 3) + byteArrayOf(flags.toByte()) +
                    vp8l(f.w, f.h, f.alpha, i),
            )
        }
        body += webpChunk("EXIF", byteArrayOf(1, 2, 3))
        return "RIFF".toByteArray() + le(4L + body.size, 4) + "WEBP".toByteArray() + body
    }

    private fun anmfBytes(file: File, i: Int): ByteArray = RandomAccessFile(file, "r").use { r ->
        val f = WebpAnim.scan(r)!!.frames[i]
        ByteArray(f.dataSize).also {
            r.seek(f.dataOffset)
            r.readFully(it)
        }
    }

    @Test fun webpCopiesKeptFramesAndComposesTheOthers() {
        val frames = listOf(
            WF(0, 0, 8, 6, false, false, false, 10),
            WF(2, 2, 4, 2, true, true, false, 20),
            WF(0, 0, 8, 6, true, true, true, 30),
            WF(2, 0, 4, 4, false, true, false, 40),
            WF(0, 0, 8, 6, false, true, false, 50),
        )
        val src = webp(8, 6, frames)
        val srcFile = tmp(src, "webp")
        val info = WebpAnim.scan(srcFile)!!
        val input = WebpInput(FileSource(srcFile), info)
        var encoded = 0
        val encoder = WebpEncoder { _, w, h ->
            encoded++
            "RIFF".toByteArray() + le(0, 4) + "WEBP".toByteArray() + vp8l(w, h, true, 100 + encoded)
        }
        val keep = listOf(0, 3, 4, 2)
        val plan = WebpWriter.plan(listOf(input), keep.map { FramePos(0, it) })
        // 3 follows a cut and depends on the canvas; 4 covers it opaque; 2 follows 4 out of order.
        assertEquals(listOf(false, true, false, true), plan.map { it.composed })
        val outFile = File.createTempFile("cut-test", ".webp").apply { deleteOnExit() }
        WebpWriter.write(listOf(input), plan, CanvasSource { _, _ -> IntArray(48) }, encoder, outFile, noProgress)
        val out = outFile.readBytes()
        assertEquals(out.size - 8L, (0..3).sumOf { (out[4 + it].toLong() and 0xFF) shl (8 * it) })
        assertTrue("alpha flag", out[20].toInt() and 0x10 != 0)
        val got = WebpAnim.scan(outFile)!!
        assertEquals(keep.map { frames[it].ms }, got.frames.map { it.durationMs })
        assertArrayEquals(anmfBytes(srcFile, 0), anmfBytes(outFile, 0))
        assertArrayEquals(anmfBytes(srcFile, 4), anmfBytes(outFile, 2))
        for (k in listOf(1, 3)) {
            val f = got.frames[k]
            assertTrue(f.covers(8, 6) && !f.blend && !f.disposeToBackground)
        }
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue(text.indexOf("ANIM") in 0 until text.indexOf("ANMF"))
        assertTrue(text.indexOf("EXIF") > text.lastIndexOf("ANMF"))
    }
}
