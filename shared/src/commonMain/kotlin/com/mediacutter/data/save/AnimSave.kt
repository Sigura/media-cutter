package com.mediacutter.data.save

import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.mediacutter.data.anim.ApngInput
import com.mediacutter.data.anim.ApngWriter
import com.mediacutter.data.anim.FadedCanvases
import com.mediacutter.data.anim.FileSource
import com.mediacutter.data.anim.GifInput
import com.mediacutter.data.anim.GifWriter
import com.mediacutter.data.anim.WebpEncoder
import com.mediacutter.data.anim.WebpInput
import com.mediacutter.data.anim.WebpWriter
import com.mediacutter.data.anim.WriteProgress
import com.mediacutter.data.media.Anim
import com.mediacutter.data.media.AnimCanvases
import com.mediacutter.data.media.AnimDecoder
import com.mediacutter.data.media.argbImage
import com.mediacutter.data.media.AnimInfo
import com.mediacutter.data.media.AnimKind
import com.mediacutter.domain.Fade
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.Layout
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/** Writes the [frames] of an animated cut to [part] with the GIF / WebP / APNG writers (todo §13.2). Blocking. */
fun writeAnimated(
    files: List<File>, infos: List<AnimInfo>, kind: AnimKind, frames: List<FramePos>, fades: Map<Int, Fade>, part: File, progress: WriteProgress,
    webp: WebpEncoder,
) {
    val srcs = files.map { FileSource(it) }
    try {
        AnimCanvases(files, infos).use { decoded ->
            val canvases = if (fades.isEmpty()) decoded else FadedCanvases(decoded)
            when (kind) {
                AnimKind.GIF -> {
                    val inputs = srcs.mapIndexed { i, s -> GifInput(s, infos[i].gif!!) }
                    BufferedOutputStream(FileOutputStream(part)).use { GifWriter.write(inputs, GifWriter.plan(inputs, frames, fades), canvases, it, progress) }
                }
                AnimKind.WEBP -> {
                    val inputs = srcs.mapIndexed { i, s -> WebpInput(s, infos[i].webp!!) }
                    WebpWriter.write(inputs, WebpWriter.plan(inputs, frames, fades), canvases, webp, part, progress)
                }
                AnimKind.APNG -> {
                    val inputs = srcs.mapIndexed { i, s -> ApngInput(s, infos[i].apng!!) }
                    BufferedOutputStream(FileOutputStream(part)).use { ApngWriter.write(inputs, ApngWriter.plan(inputs, frames, fades), canvases, it, progress) }
                }
            }
        }
    } finally {
        srcs.forEach { it.close() }
    }
}

/** *Combine* to GIF: every output frame composed on a transparent canvas, the row's frames side by side or each input's frames in its rect. */
fun writeCombinedGif(job: CombineJob, part: File, progress: WriteProgress) {
    val plan = job.plan
    val out = ImageBitmap(plan.width, plan.height, ImageBitmapConfig.Argb8888)
    val canvas = Canvas(out)
    val paint = Paint().apply { filterQuality = FilterQuality.Low }
    val clear = Paint().apply { blendMode = BlendMode.Clear }
    val pixels = IntArray(plan.width * plan.height)
    val frames = arrayOfNulls<ImageBitmap>(job.inputs.size)
    val decoders = arrayOfNulls<AnimDecoder>(job.inputs.size)
    fun decoder(i: Int) = decoders[i] ?: Anim.open(job.inputs[i].file, job.inputs[i].anim!!).also { decoders[i] = it }
    fun draw(i: Int) {
        val d = decoder(i)
        if (!d.next()) throw IOException("${job.inputs[i].file.name} ended early")
        val a = job.inputs[i].anim!!
        val b = argbImage(d.canvas, a.width, a.height, frames[i]).also { frames[i] = it }
        val p = plan.placements[i]
        canvas.drawImageRect(b, dstOffset = IntOffset(p.x, p.y), dstSize = IntSize(p.width, p.height), paint = paint)
    }
    fun erase() = canvas.drawRect(0f, 0f, plan.width.toFloat(), plan.height.toFloat(), clear)
    fun pixels(): IntArray = pixels.also { out.readPixels(it) }
    try {
        BufferedOutputStream(FileOutputStream(part)).use { o ->
            if (plan.layout == Layout.SIDE_BY_SIDE) {
                val delayCs = (100 / plan.fps!!).roundToInt()
                GifWriter.writeFrames(plan.width, plan.height, plan.frames!!, o, progress, job.lossyGif) {
                    erase()
                    job.inputs.indices.forEach(::draw)
                    pixels() to delayCs
                }
            } else {
                val order = job.inputs.flatMapIndexed { i, p -> p.anim!!.delaysMs.indices.map { i to it } }
                GifWriter.writeFrames(plan.width, plan.height, order.size, o, progress, job.lossyGif) { k ->
                    val (i, f) = order[k]
                    if (i > 0 && f == 0) {
                        decoders[i - 1]?.close()
                        decoders[i - 1] = null
                    }
                    erase()
                    draw(i)
                    pixels() to (job.inputs[i].anim!!.delaysMs[f] + 5) / 10
                }
            }
        }
    } finally {
        decoders.forEach { it?.close() }
    }
}
