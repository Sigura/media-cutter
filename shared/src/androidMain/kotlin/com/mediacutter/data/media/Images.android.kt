package com.mediacutter.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.mediacutter.data.anim.WebpEncoder
import java.io.ByteArrayOutputStream
import java.io.IOException

actual fun argbImage(canvas: IntArray, w: Int, h: Int, reuse: ImageBitmap?): ImageBitmap {
    val b = reuse?.asAndroidBitmap() ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    b.setPixels(canvas, 0, w, 0, 0, w, h)
    return b.asImageBitmap()
}

actual fun scaledArgbImage(canvas: IntArray, w: Int, h: Int, tw: Int, th: Int): ImageBitmap {
    val full = Bitmap.createBitmap(canvas, w, h, Bitmap.Config.ARGB_8888)
    val small = Bitmap.createScaledBitmap(full, tw, th, true)
    if (small !== full) full.recycle()
    return small.asImageBitmap()
}

actual fun frameCanvas(w: Int, h: Int): FrameCanvas = BitmapCanvas(w, h)

/** Frames drawn with the platform decoder on one full-size bitmap. */
private class BitmapCanvas(private val w: Int, private val h: Int) : FrameCanvas {
    private val bitmap: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val draw = Canvas(bitmap)
    private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val over = Paint()
    private val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private var saved: Bitmap? = null

    override fun clear() = draw.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

    override fun clearRect(x: Int, y: Int, w: Int, h: Int) {
        draw.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), clear)
    }

    override fun drawFrame(bytes: ByteArray, x: Int, y: Int, blend: Boolean): Boolean {
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        draw.drawBitmap(b, x.toFloat(), y.toFloat(), if (blend) over else replace)
        b.recycle()
        return true
    }

    override fun save() {
        val s = saved ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { saved = it }
        Canvas(s).drawBitmap(bitmap, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) })
    }

    override fun restore() {
        saved?.let { draw.drawBitmap(it, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }) }
    }

    override fun pixels(out: IntArray) = bitmap.getPixels(out, 0, w, 0, 0, w, h)

    override fun close() {
        bitmap.recycle()
        saved?.recycle()
    }
}

/** Composed WebP frames through the platform encoder: lossless on API 30+, quality 100 below. */
object PlatformWebpEncoder : WebpEncoder {
    override fun encode(canvas: IntArray, width: Int, height: Int): ByteArray {
        val b = Bitmap.createBitmap(canvas, width, height, Bitmap.Config.ARGB_8888)
        try {
            val out = ByteArrayOutputStream()
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            if (!b.compress(format, 100, out)) throw IOException("The WebP encoder failed")
            return out.toByteArray()
        } finally {
            b.recycle()
        }
    }
}
