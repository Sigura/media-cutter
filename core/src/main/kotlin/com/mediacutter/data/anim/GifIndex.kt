package com.mediacutter.data.anim

/** One GIF frame in the file: bytes [start] until [end] are its graphic control extension (if any), descriptor and data. */
class GifFrameRef(
    val start: Long,
    val end: Long,
    /** Offset of the graphic control extension (`21 F9`), or -1. */
    val gce: Long,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    /** 0–1 leave, 2 clear to transparent, 3 restore previous. */
    val disposal: Int,
    val transparent: Boolean,
    val delayMs: Int,
    /** Has its own colour table: it can be copied into a file with another global table. */
    val localTable: Boolean = false,
)

class GifIndexInfo(
    val width: Int,
    val height: Int,
    /** Header, logical screen descriptor and global colour table. */
    val headerEnd: Long,
    /** The `NETSCAPE2.0` looping block, or null. */
    val loop: LongRange?,
    val frames: List<GifFrameRef>,
) {
    /** A frame that draws every pixel of the canvas: it doesn't depend on the frames before it. */
    fun selfContained(i: Int): Boolean {
        val f = frames[i]
        return !f.transparent && f.x == 0 && f.y == 0 && f.width >= width && f.height >= height
    }
}

/**
 * The byte layout of a GIF (todo §13.2): where each frame starts and ends, so a cut can copy kept
 * frames byte for byte. Reads, never decodes. A truncated file keeps its complete frames.
 */
object GifIndex {
    fun scan(src: ByteSource, isCancelled: () -> Boolean = { false }): GifIndexInfo {
        val r = Reader(src)
        if (src.size < 13 || r.u8(0) != 'G'.code || r.u8(1) != 'I'.code || r.u8(2) != 'F'.code) throw GifFormatException("not a GIF")
        val w = r.u16(6)
        val h = r.u16(8)
        val packed = r.u8(10)
        var pos = 13L
        if (packed and 0x80 != 0) pos += 3L * (1 shl ((packed and 7) + 1))
        val headerEnd = pos
        var loop: LongRange? = null
        val frames = ArrayList<GifFrameRef>()
        var gce = -1L
        var disposal = 0
        var transparent = false
        var delay = 100
        try {
            while (pos < src.size) {
                if (isCancelled()) throw InterruptedException()
                when (r.u8(pos)) {
                    0x21 -> {
                        val label = r.u8(pos + 1)
                        val blockStart = pos
                        if (label == 0xF9) {
                            gce = pos
                            val p = r.u8(pos + 3)
                            disposal = (p shr 2) and 7
                            transparent = p and 1 != 0
                            delay = GifCodec.normalizeDelayMs(r.u16(pos + 4))
                        }
                        val app = label == 0xFF && r.u8(pos + 2) == 11 && r.ascii(pos + 3, 11) == "NETSCAPE2.0"
                        pos = r.skipSubBlocks(pos + 2)
                        if (app && loop == null) loop = blockStart until pos
                    }
                    0x2C -> {
                        val start = if (gce >= 0) gce else pos
                        val fx = r.u16(pos + 1)
                        val fy = r.u16(pos + 3)
                        val fw = r.u16(pos + 5)
                        val fh = r.u16(pos + 7)
                        val p = r.u8(pos + 9)
                        pos += 10
                        if (p and 0x80 != 0) pos += 3L * (1 shl ((p and 7) + 1))
                        pos = r.skipSubBlocks(pos + 1) // after the LZW minimum code size
                        frames.add(GifFrameRef(start, pos, gce, fx, fy, fw, fh, disposal, transparent, delay, localTable = p and 0x80 != 0))
                        gce = -1
                        disposal = 0
                        transparent = false
                        delay = 100
                    }
                    else -> break // trailer or junk
                }
            }
        } catch (e: java.io.EOFException) {
            // Truncated: the complete frames stay.
        }
        if (frames.isEmpty()) throw GifFormatException("GIF has no frames")
        return GifIndexInfo(w, h, headerEnd, loop, frames)
    }

    private class Reader(val src: ByteSource) {
        private val one = ByteArray(16)

        fun u8(pos: Long): Int {
            if (src.read(pos, one, 0, 1) < 1) throw java.io.EOFException()
            return one[0].toInt() and 0xff
        }

        fun u16(pos: Long) = u8(pos) or (u8(pos + 1) shl 8)

        fun ascii(pos: Long, n: Int): String {
            if (src.read(pos, one, 0, n) < n) throw java.io.EOFException()
            return String(one, 0, n, Charsets.ISO_8859_1)
        }

        /** Skips the sub-blocks starting at [pos]; returns the offset after the terminator. */
        fun skipSubBlocks(pos: Long): Long {
            var p = pos
            while (true) {
                val n = u8(p)
                p += 1 + n
                if (n == 0) return p
                if (p > src.size) throw java.io.EOFException()
            }
        }
    }
}
