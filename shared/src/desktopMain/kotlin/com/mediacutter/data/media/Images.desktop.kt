package com.mediacutter.data.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.mediacutter.data.anim.WebpEncoder
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

// An ARGB int in little-endian bytes is B, G, R, A: Skia's BGRA_8888.
private fun unpremul(w: Int, h: Int) = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)

private fun bytesOf(canvas: IntArray, n: Int): ByteArray {
    val b = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
    b.asIntBuffer().put(canvas, 0, n)
    return b.array()
}

private fun rasterOf(canvas: IntArray, w: Int, h: Int): Image = Image.makeRaster(unpremul(w, h), bytesOf(canvas, w * h), w * 4)

actual fun argbImage(canvas: IntArray, w: Int, h: Int, reuse: ImageBitmap?): ImageBitmap = rasterOf(canvas, w, h).toComposeImageBitmap()

actual fun scaledArgbImage(canvas: IntArray, w: Int, h: Int, tw: Int, th: Int): ImageBitmap {
    val src = rasterOf(canvas, w, h)
    val surface = Surface.makeRasterN32Premul(tw, th)
    surface.canvas.drawImageRect(src, Rect.makeWH(w.toFloat(), h.toFloat()), Rect.makeWH(tw.toFloat(), th.toFloat()), SamplingMode.MITCHELL, null, true)
    return surface.makeImageSnapshot().toComposeImageBitmap()
}

actual fun frameCanvas(w: Int, h: Int): FrameCanvas = SkiaCanvas(w, h)

/** Frames decoded by Skia (PNG and WebP) drawn on one premultiplied bitmap. */
private class SkiaCanvas(private val w: Int, private val h: Int) : FrameCanvas {
    private val bitmap = Bitmap().apply { allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)) }
    private val draw = Canvas(bitmap)
    private val replace = Paint().apply { blendMode = BlendMode.SRC }
    private val over = Paint()
    private val clear = Paint().apply { blendMode = BlendMode.CLEAR }
    private var saved: Bitmap? = null

    override fun clear() {
        bitmap.erase(0)
    }

    override fun clearRect(x: Int, y: Int, w: Int, h: Int) {
        draw.drawRect(Rect.makeXYWH(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat()), clear)
    }

    override fun drawFrame(bytes: ByteArray, x: Int, y: Int, blend: Boolean): Boolean {
        val img = try {
            Image.makeFromEncoded(bytes)
        } catch (e: IllegalArgumentException) {
            return false
        }
        img.use { draw.drawImage(it, x.toFloat(), y.toFloat(), if (blend) over else replace) }
        return true
    }

    override fun save() {
        saved?.close()
        saved = bitmap.makeClone()
    }

    override fun restore() {
        val s = saved ?: return
        Image.makeFromBitmap(s).use { draw.drawImage(it, 0f, 0f, replace) }
    }

    override fun pixels(out: IntArray) {
        val bytes = bitmap.readPixels(unpremul(w, h), w * 4, 0, 0) ?: throw java.io.IOException("can't read the canvas")
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(out, 0, w * h)
    }

    override fun close() {
        draw.close()
        bitmap.close()
        saved?.close()
    }
}

/** Composed WebP frames through Skia's encoder: quality 100 is lossless. */
object SkiaWebpEncoder : WebpEncoder {
    override fun encode(canvas: IntArray, width: Int, height: Int): ByteArray =
        rasterOf(canvas, width, height).use { it.encodeToData(EncodedImageFormat.WEBP, 100)?.bytes } ?: throw java.io.IOException("The WebP encoder failed")
}
