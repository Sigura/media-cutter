package com.mediacutter.desktop.video

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.domain.FrameTable
import com.mediacutter.ui.cut.VideoPlayer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * The preview's [VideoPlayer] on the desktop: a paused seek decodes the one frame with ffmpeg;
 * playing reads ffmpeg's frames from the position on and shows each when the sound ([AudioOut])
 * reaches its time, or by the wall clock when there is no sound.
 * At the end of a file it goes on with the next one, as a playlist does. Positions are ms from the
 * file's first frame, as in the frame tables.
 */
class FfmpegPlayer(
    files: List<File>,
    private val listener: VideoPlayer.Listener,
    private val table: (Int) -> FrameTable,
    /** The picture size of source i, turned upright. */
    private val size: (Int) -> Pair<Int, Int>,
    /** Source i has a sound track. */
    private val hasSound: (Int) -> Boolean,
    /** Where the sound plays; null plays the picture alone. */
    private val sink: () -> PcmSink? = PcmSink::open,
) : VideoPlayer {
    private val files = files.toMutableList()
    private var frame by mutableStateOf<ImageBitmap?>(null)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "preview").apply { isDaemon = true } }

    /** Bumped by every seek, play and pause: work of an older generation stops. */
    @Volatile private var generation = 0
    @Volatile private var playing = false
    @Volatile private var current: Process? = null

    @Volatile override var buffering = false
        private set
    @Volatile override var ended = false
        private set
    @Volatile override var source = 0
        private set
    @Volatile override var positionMs = 0L
        private set

    override fun seekTo(source: Int, ms: Long) {
        this.source = source.coerceIn(0, files.size - 1)
        positionMs = ms
        ended = false
        if (playing) startPlaying() else showStill()
    }

    override fun play() {
        // After the end, as ExoPlayer after STATE_ENDED, playing starts again from the position.
        if (!playing || ended) {
            playing = true
            ended = false
            startPlaying()
        }
    }

    override fun pause() {
        playing = false
        generation++
        current?.destroy()
    }

    override fun add(file: File) {
        files.add(file)
    }

    override fun release() {
        pause()
        worker.shutdownNow()
    }

    /** Preview size: the picture fitted into 1280×720, even sides. */
    private fun outSize(source: Int): Pair<Int, Int> {
        val (w, h) = size(source)
        val s = minOf(1.0, 1280.0 / w.coerceAtLeast(1), 720.0 / h.coerceAtLeast(1))
        return ((w * s).toInt() / 2 * 2).coerceAtLeast(2) to ((h * s).toInt() / 2 * 2).coerceAtLeast(2)
    }

    /** Absolute time of the frame under [ms] in [source], half a millisecond early (see the thumbnailer). */
    private fun seekUs(source: Int, ms: Long): Long {
        val t = table(source)
        return t.baseUs + t.timeUs(t.frameAt(ms * 1000)) - 500
    }

    private fun showStill() {
        val gen = ++generation
        current?.destroy()
        buffering = true
        val src = source
        val ms = positionMs
        worker.execute {
            if (gen != generation) return@execute
            val (w, h) = outSize(src)
            val img = try {
                bgraImage(
                    listOf(
                        Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-seek_timestamp", "1", "-ss", Ffmpeg.us(seekUs(src, ms)),
                        "-i", files[src].path, "-frames:v", "1", "-an", "-vf", "scale=$w:$h", "-pix_fmt", "bgra", "-f", "rawvideo", "-",
                    ),
                    w, h,
                )
            } catch (e: IOException) {
                Log.w(TAG, "Preview of ${files[src].path} at $ms ms failed", e)
                onMain { listener.onError("This frame can't be decoded.") }
                null
            }
            if (gen != generation) return@execute
            if (img != null) frame = img
            buffering = false
            onMain { listener.onReady() }
        }
    }

    private fun startPlaying() {
        val gen = ++generation
        current?.destroy()
        val src = source
        val ms = positionMs
        worker.execute { playFrom(gen, src, ms) }
    }

    /** Plays [src] from [ms], then the files after it; stops when [generation] moves on. */
    private fun playFrom(gen: Int, src: Int, ms: Long) {
        var s = src
        var fromUs = seekUs(src, ms)
        while (gen == generation) {
            val (w, h) = outSize(s)
            val p = Ffmpeg.start(
                listOf(
                    Ffmpeg.ffmpeg!!, "-hide_banner", "-nostdin", "-seek_timestamp", "1", "-ss", Ffmpeg.us(fromUs), "-i", files[s].path,
                    "-copyts", "-an", "-fps_mode", "passthrough", "-vf", "scale=$w:$h,showinfo", "-pix_fmt", "bgra", "-f", "rawvideo", "-",
                ),
            )
            current = p
            val pts = LinkedBlockingQueue<Long>()
            val err = Drain(p.errorStream) { l ->
                if ("Parsed_showinfo" in l) Regex("""pts_time:\s*(-?[0-9.]+)""").find(l)?.groupValues?.get(1)?.toDoubleOrNull()?.let { pts.add(Math.round(it * 1e6)) }
            }
            val base = table(s).baseUs
            val input = DataInputStream(p.inputStream.buffered(1 shl 22))
            val sound = if (hasSound(s)) startSound(files[s], fromUs) else null
            // Without sound (or once it ends) the picture keeps time by the wall clock from the frame then on screen.
            var clock0 = 0L
            var pts0 = Long.MIN_VALUE
            try {
                while (gen == generation) {
                    val bytes = ByteArray(w * h * 4)
                    try {
                        input.readFully(bytes)
                    } catch (e: EOFException) {
                        break
                    }
                    val t = pts.poll(10, TimeUnit.SECONDS) ?: break
                    var late = false
                    while (gen == generation) {
                        val a = sound?.clockUs()
                        val aheadUs = if (a != null) {
                            pts0 = Long.MIN_VALUE
                            t - a
                        } else {
                            if (pts0 == Long.MIN_VALUE) {
                                clock0 = System.nanoTime()
                                pts0 = t
                            }
                            t - pts0 - (System.nanoTime() - clock0) / 1000
                        }
                        // A picture a tenth of a second behind the sound is skipped, so the picture catches up.
                        late = a != null && aheadUs < -100_000
                        if (aheadUs <= 0) break
                        Thread.sleep(minOf(aheadUs / 1000, 20).coerceAtLeast(1))
                    }
                    if (gen != generation) break
                    source = s
                    positionMs = (t - base) / 1000
                    if (!late) frame = Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, w * 4).toComposeImageBitmap()
                }
            } catch (e: IOException) {
                Log.w(TAG, "Playback of ${files[s].path} stopped: ${err.tail()}", e)
            } catch (e: InterruptedException) {
                // release() stops the worker.
                return
            } finally {
                p.destroy()
                sound?.close()
            }
            if (gen != generation) return
            if (s + 1 >= files.size) {
                ended = true
                return
            }
            s++
            fromUs = table(s).baseUs - 500
        }
    }

    /** The sound from [fromUs]; null plays the picture alone (no output, or ffmpeg can't start). */
    private fun startSound(file: File, fromUs: Long): AudioOut? {
        val out = sink() ?: return null
        return try {
            AudioOut(file, fromUs, out)
        } catch (e: IOException) {
            Log.w(TAG, "Sound of ${file.path} can't start", e)
            out.close()
            null
        }
    }

    private fun onMain(f: () -> Unit) = SwingUtilities.invokeLater(f)

    @Composable
    override fun Surface(modifier: Modifier) {
        frame?.let { Image(it, null, modifier, contentScale = ContentScale.Fit) }
    }
}
