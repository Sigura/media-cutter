package com.mediacutter.data.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.opengl.GLES20
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.mediacutter.data.Messages
import com.mediacutter.data.UiMessage
import com.mediacutter.data.anim.GifWriter
import com.mediacutter.data.anim.WriteProgress
import com.mediacutter.data.exportErrorText
import com.mediacutter.data.fs.Paths
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.Anim
import com.mediacutter.data.media.AnimDecoder
import com.mediacutter.data.media.Probed
import com.mediacutter.domain.Combine
import com.mediacutter.domain.CombineKind
import com.mediacutter.domain.CombinePlan
import com.mediacutter.domain.CombineRules
import com.mediacutter.domain.Layout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

/** What *Combine* writes: [plan] of [inputs] to [target]. */
data class CombineJob(
    val inputs: List<Probed>,
    val plan: CombinePlan,
    val target: File,
    /** Side by side: the input whose sound is kept, null for none. */
    val audioFrom: Int?,
    val hevc: Boolean,
    val lossyGif: Boolean,
)

/**
 * Writes combined files: videos through a Media3 Transformer composition (one sequence per input
 * side by side, composed by the default compositor; one sequence of all inputs one after
 * another), GIFs through [GifWriter.writeFrames]. Progress and Cancel go through [Saves.running];
 * the file is written to `name.part` and renamed when complete.
 */
@OptIn(UnstableApi::class)
class Combines(private val context: Context, private val scope: CoroutineScope, private val messages: Messages, private val saves: Saves) {
    fun hevcSupported(): Boolean = EncoderUtil.getSupportedEncoders(MimeTypes.VIDEO_H265).isNotEmpty()

    /** Some encoder of [mime] on this device can write a [w]×[h] video. Blocking (reads the codec list once). */
    fun sizeSupported(mime: String, w: Int, h: Int): Boolean {
        val encoders = EncoderUtil.getSupportedEncoders(mime)
        // No encoder listed: nothing to check against, and Transformer's own fallback decides.
        return encoders.isEmpty() || encoders.any { EncoderUtil.isSizeSupported(it, mime, w, h) }
    }

    /** The rules with this device's H.264 size limits. Plans made with them must be made off the main thread. */
    fun rules(): CombineRules = CombineRules(videoSizeOk = { w, h -> sizeSupported(MimeTypes.VIDEO_H264, w, h) })

    /** [onSaved] gets the finished file and its MediaStore URI; the message saying so is the caller's. */
    fun start(job: CombineJob, onSaved: (File, Uri?) -> Unit) {
        saves.launchReading(job.inputs.map { it.file }) {
            withContext(Dispatchers.IO) { job.target.parentFile?.mkdirs() }
            if (job.inputs[0].input.kind == CombineKind.GIF) runGif(job, onSaved) else runVideo(job, onSaved)
        }
    }

    private sealed interface Outcome {
        data object Done : Outcome
        class Failed(val e: ExportException) : Outcome
        data object Cancelled : Outcome
    }

    private suspend fun runVideo(job: CombineJob, onSaved: (File, Uri?) -> Unit) {
        val target = job.target
        val part = File(target.path + ".part")
        saves.withPart(part) {
            val outcome = CompletableDeferred<Outcome>()
            var transformer: Transformer? = null
            val task = SaveTask(target.name) {
                transformer?.cancel()
                outcome.complete(Outcome.Cancelled)
            }
            task.preparing = true
            saves.running.add(task)
            try {
                val settings = VideoEncoderSettings.Builder().setBitrate(Combine.videoBitrate(job.inputs.map { it.input }, job.plan)).build()
                // Plans are sized for H.264; HEVC encoders sometimes stop at a smaller frame.
                val hevc = job.hevc && withContext(Dispatchers.IO) { sizeSupported(MimeTypes.VIDEO_H265, job.plan.width, job.plan.height) }
                val t = Transformer.Builder(context)
                    .setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                    .setEncoderFactory(DefaultEncoderFactory.Builder(context).setRequestedVideoEncoderSettings(settings).build())
                    // Media3's own MP4 muxer writes the moov box at the front (faststart).
                    .setMuxerFactory(InAppMp4Muxer.Factory())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            outcome.complete(Outcome.Done)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            outcome.complete(Outcome.Failed(exportException))
                        }
                    })
                    .build()
                transformer = t
                val poll = scope.launch {
                    val h = ProgressHolder()
                    while (true) {
                        if (t.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) task.progress = h.progress / 100f
                        delay(250)
                    }
                }
                val result = try {
                    t.start(composition(job), part.path)
                    task.preparing = false
                    outcome.await()
                } catch (e: IllegalArgumentException) {
                    Outcome.Failed(ExportException.createForUnexpected(e))
                } catch (e: IllegalStateException) {
                    Outcome.Failed(ExportException.createForUnexpected(e))
                } finally {
                    poll.cancel()
                }
                when (result) {
                    Outcome.Cancelled -> withContext(Dispatchers.IO) { part.delete() }
                    is Outcome.Failed -> {
                        Log.w(TAG, "Combine to ${target.path} failed: ${ExportException.getErrorCodeName(result.e.errorCode)}", result.e)
                        withContext(Dispatchers.IO) { part.delete() }
                        messages.show(UiMessage(saves.failText(target, exportErrorText(result.e.errorCode)), long = true))
                    }
                    Outcome.Done -> finish(part, target, onSaved)
                }
            } finally {
                saves.running.remove(task)
            }
        }
    }

    private fun composition(job: CombineJob): Composition =
        if (job.plan.layout == Layout.SIDE_BY_SIDE) rowComposition(job) else sequenceComposition(job)

    /** One sequence per input, each clipped to the row's frame count, sped to the row's frame rate and scaled to its tile. */
    private fun rowComposition(job: CombineJob): Composition {
        val plan = job.plan
        val n = plan.frames!!
        val sequences = job.inputs.mapIndexed { i, p ->
            val t = p.table!!
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setEndPositionUs(if (n >= t.count) C.TIME_END_OF_SOURCE else t.timeUs(n))
                .build()
            val item = MediaItem.Builder().setUri(Uri.fromFile(p.file)).setClippingConfiguration(clipping).build()
            val audio = ArrayList<AudioProcessor>()
            val video = ArrayList<Effect>()
            val speed = plan.speeds[i].toFloat()
            if (abs(speed - 1) > 1e-4f) {
                val pair = Effects.createExperimentalSpeedChangingEffect(ConstantSpeed(speed))
                audio.add(pair.first)
                video.add(pair.second)
            }
            video.add(scaleTo(plan.placements[i].width, plan.placements[i].height, p.input.height))
            val edited = EditedMediaItem.Builder(item).setRemoveAudio(i != job.audioFrom).setEffects(Effects(audio, video)).build()
            EditedMediaItemSequence.Builder(edited).build()
        }
        return Composition.Builder(sequences).setVideoCompositorSettings(RowSettings(plan)).build()
    }

    /** All inputs in one sequence, each scaled to its rect and padded to the frame; silence where an input has no sound. */
    private fun sequenceComposition(job: CombineJob): Composition {
        val plan = job.plan
        val items = job.inputs.mapIndexed { i, p ->
            val pl = plan.placements[i]
            val video = ArrayList<Effect>()
            if (pl.width != p.input.width || pl.height != p.input.height) video.add(scaleTo(pl.width, pl.height, p.input.height))
            if (pl.width != plan.width || pl.height != plan.height) {
                val sx = plan.width.toFloat() / pl.width
                val sy = plan.height.toFloat() / pl.height
                // A crop larger than the picture pads it: the area around it is left black.
                video.add(Crop(-sx, sx, -sy, sy))
            }
            val f = plan.fps
            if (f != null && p.input.fps > f * 1.001) video.add(FrameDropEffect.createDefaultFrameDropEffect(f.toFloat()))
            EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(p.file))).setEffects(Effects(emptyList(), video)).build()
        }
        return Composition.Builder(EditedMediaItemSequence.Builder(items).build())
            .experimentalSetForceAudioTrack(job.inputs.any { it.input.hasAudio })
            .build()
    }

    /** Mipmaps when shrinking, so a large downscale averages pixels instead of skipping them. */
    private fun scaleTo(w: Int, h: Int, fromHeight: Int): Presentation {
        val p = Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_STRETCH_TO_FIT)
        return if (h < fromHeight) p.copyWithTextureMinFilter(GLES20.GL_LINEAR_MIPMAP_LINEAR) else p
    }

    private class ConstantSpeed(private val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long) = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }

    /** The compositor's frame is the row; each input's tile is drawn at its own pixel size, its left edge at its x. */
    private class RowSettings(private val plan: CombinePlan) : VideoCompositorSettings {
        override fun getOutputSize(inputSizes: List<Size>) = Size(plan.width, plan.height)

        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
            val p = plan.placements[inputId]
            return StaticOverlaySettings.Builder()
                .setOverlayFrameAnchor(-1f, 0f)
                .setBackgroundFrameAnchor(-1f + 2f * p.x / plan.width, 0f)
                .build()
        }
    }

    private suspend fun runGif(job: CombineJob, onSaved: (File, Uri?) -> Unit) {
        val target = job.target
        val part = File(target.path + ".part")
        saves.withPart(part) {
            val stop = AtomicBoolean(false)
            val task = SaveTask(target.name) { stop.set(true) }
            saves.running.add(task)
            val progress = WriteProgress { k, total ->
                task.progress = k / total.toFloat()
                stop.get()
            }
            val done = try {
                withContext(Dispatchers.IO) { writeGif(job, part, progress) }
                true
            } catch (e: InterruptedException) {
                false
            } catch (e: IOException) {
                Log.w(TAG, "Combine to ${target.path} failed", e)
                messages.show(UiMessage(saves.failText(target, e.message ?: e.javaClass.simpleName), long = true))
                false
            } finally {
                saves.running.remove(task)
            }
            if (done) finish(part, target, onSaved) else withContext(Dispatchers.IO) { part.delete() }
        }
    }

    /** Composes every output frame on a transparent canvas: the row's frames side by side, or each input's frames in its rect. */
    private fun writeGif(job: CombineJob, part: File, progress: WriteProgress) {
        val plan = job.plan
        val out = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val pixels = IntArray(plan.width * plan.height)
        val frames = job.inputs.map { Bitmap.createBitmap(it.anim!!.width, it.anim.height, Bitmap.Config.ARGB_8888) }
        val decoders = arrayOfNulls<AnimDecoder>(job.inputs.size)
        fun decoder(i: Int) = decoders[i] ?: Anim.open(job.inputs[i].file, job.inputs[i].anim!!).also { decoders[i] = it }
        fun draw(i: Int) {
            val d = decoder(i)
            if (!d.next()) throw IOException("${job.inputs[i].file.name} ended early")
            val b = frames[i]
            b.setPixels(d.canvas, 0, b.width, 0, 0, b.width, b.height)
            val p = plan.placements[i]
            canvas.drawBitmap(b, null, Rect(p.x, p.y, p.x + p.width, p.y + p.height), paint)
        }
        fun pixels(): IntArray = pixels.also { out.getPixels(it, 0, plan.width, 0, 0, plan.width, plan.height) }
        try {
            BufferedOutputStream(FileOutputStream(part)).use { o ->
                if (plan.layout == Layout.SIDE_BY_SIDE) {
                    val delayCs = (100 / plan.fps!!).roundToInt()
                    GifWriter.writeFrames(plan.width, plan.height, plan.frames!!, o, progress, job.lossyGif) {
                        out.eraseColor(Color.TRANSPARENT)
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
                        out.eraseColor(Color.TRANSPARENT)
                        draw(i)
                        pixels() to (job.inputs[i].anim!!.delaysMs[f] + 5) / 10
                    }
                }
            }
        } finally {
            decoders.forEach { it?.close() }
            frames.forEach { it.recycle() }
            out.recycle()
        }
    }

    /** Moves the finished [part] into place (over an earlier result of the same files), scans it and hands it on. */
    private suspend fun finish(part: File, target: File, onSaved: (File, Uri?) -> Unit) {
        if (!withContext(Dispatchers.IO) { part.renameTo(target) }) {
            withContext(Dispatchers.IO) { part.delete() }
            messages.show(UiMessage("Couldn't write ${target.name}", long = true))
            return
        }
        onSaved(target, Paths.scan(context, target.path)[0])
    }
}
