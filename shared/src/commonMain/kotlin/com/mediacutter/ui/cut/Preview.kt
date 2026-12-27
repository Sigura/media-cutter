package com.mediacutter.ui.cut

import com.mediacutter.data.fs.uptimeMillis
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.argbImage
import com.mediacutter.data.media.Anim
import com.mediacutter.data.media.AnimDecoder
import com.mediacutter.data.media.Source
import com.mediacutter.domain.FramePos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** What playback shows: every block in order, the result (removed blocks skipped), or the selected block in a loop. */
enum class PlayMode { ALL, RESULT, LOOP }

/**
 * The preview (todo §13.1): one ExoPlayer over the source files for video, seeking exactly to the
 * frame under the playhead or a dragged edge; the editor's own frame decoders for animations.
 * *Play result* seeks over removed blocks (Media3 1.7's `CompositionPlayer` is still experimental).
 * While playing, playback moves the editor's playhead; any other move pauses it first.
 */
@Stable
class Preview(private val editor: CutEditor, private val scope: CoroutineScope, players: VideoPlayer.Factory?) {
    var playing by mutableStateOf(false)
        private set
    var mode by mutableStateOf(PlayMode.ALL)
        private set

    /** The animation frame on screen (animations only). */
    var animFrame by mutableStateOf<ImageBitmap?>(null)
        private set

    /** A playback error the screen shows instead of the picture. */
    var error by mutableStateOf<String?>(null)
        private set

    val player: VideoPlayer? = if (editor.isVideo) players?.create(editor.sources.map { it.file }, object : VideoPlayer.Listener {
        override fun onReady() = seekPending()

        override fun onError(text: String) {
            error = text
            stopPlaying()
        }
    }) else null
    private var playJob: Job? = null

    /** Adds the last appended source to the player. */
    fun sourceAdded() {
        player?.add(editor.sources.last().file)
    }

    // ------------------------------------------------------------------ showing a frame

    private var pending: FramePos? = null
    private var lastSeek = 0L

    /**
     * Shows frame [p]. Video seeks exactly, to the middle of the frame so rounding to ms never shows
     * the one before; while a seek is still running only the newest target is kept.
     */
    fun show(p: FramePos) {
        val pl = player
        if (pl == null) {
            showAnim(p)
            return
        }
        pending = p
        val now = uptimeMillis()
        if (!pl.buffering || now - lastSeek > 120) seekPending()
    }

    private fun seekPending() {
        val pl = player ?: return
        val p = pending ?: return
        pending = null
        lastSeek = uptimeMillis()
        if (!playing) pl.expectFrame(p, editor.table(p.source))
        pl.seekTo(p.source, midMs(p))
    }

    private fun midMs(p: FramePos): Long {
        val t = editor.table(p.source)
        return (t.timeUs(p.frame) + t.timeUs(p.frame + 1)) / 2 / 1000
    }

    // Animations: one decoder, going on when the target is ahead, starting over from a start frame otherwise.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val animThread = Dispatchers.Default.limitedParallelism(1)
    private var decoder: AnimDecoder? = null
    private var decoderSource = -1
    private var animTarget: FramePos? = null
    private var animJob: Job? = null
    private var bitmaps = arrayOfNulls<ImageBitmap>(2)
    private var flip = 0

    private fun showAnim(p: FramePos) {
        animTarget = p
        if (animJob?.isActive == true) return
        animJob = scope.launch {
            while (true) {
                val t = animTarget ?: break
                animTarget = null
                val img = withContext(animThread) { decodeAnim(t) }
                if (img != null) animFrame = img
                if (animTarget == null) break
            }
        }
    }

    private fun decodeAnim(p: FramePos): ImageBitmap? {
        val s = editor.sources.getOrNull(p.source) as? Source.Animated ?: return null
        return try {
            var d = decoder
            if (d == null || decoderSource != p.source || d.index >= p.frame || s.info.startFor(p.frame) > d.index) {
                d?.close()
                d = Anim.open(s.file, s.info, p.frame)
                decoder = d
                decoderSource = p.source
            }
            while (d.index < p.frame) if (!d.next()) return null
            // Two bitmaps used in turn: the one on screen is never written.
            flip = 1 - flip
argbImage(d.canvas, s.width, s.height, bitmaps[flip]?.takeIf { it.width == s.width && it.height == s.height }).also { bitmaps[flip] = it }
        } catch (e: IOException) {
            Log.w(TAG, "Frame ${p.frame} of ${s.path} can't be decoded", e)
            error = "Frame ${p.frame + 1} can't be decoded."
            null
        }
    }

    // ------------------------------------------------------------------ playback

    fun toggle(m: PlayMode = PlayMode.ALL) = if (playing && mode == m) stopPlaying() else play(m)

    fun play(m: PlayMode) {
        stopPlaying()
        mode = m
        val cut = editor.cut
        var i = editor.currentIndex
        val result = m == PlayMode.RESULT
        // At the end of what this mode plays, playback starts over from the beginning.
        val atEnd = editor.current.frame >= cut[i].last && cut.nextPlayed(i, skipRemoved = result) < 0
        if (m == PlayMode.ALL && atEnd) {
            i = 0
            editor.seek(FramePos(cut[0].source, cut[0].first), 0)
        }
        if (result) {
            i = (if (atEnd) -1 else cut.keptFrom(i)).takeIf { it >= 0 } ?: cut.keptFrom(0)
            if (i < 0) return
            if (atEnd || i != editor.currentIndex) editor.seek(FramePos(cut[i].source, cut[i].first), i)
        }
        if (m == PlayMode.LOOP) {
            i = editor.selected.takeIf { it >= 0 } ?: i
            editor.seek(FramePos(cut[i].source, cut[i].first), i)
        }
        playing = true
        val pl = player
        if (pl != null) {
            pl.seekTo(editor.current.source, midMs(editor.current))
            pl.play()
            playJob = scope.launch { followVideo(pl, i) }
        } else {
            playJob = scope.launch { playAnim(i) }
        }
    }

    fun stopPlaying() {
        playJob?.cancel()
        playJob = null
        player?.pause()
        playing = false
    }

    /** The block after [i] in the current mode, or -1 when playback ends. */
    private fun nextBlock(i: Int, loopBlock: Int): Int = when (mode) {
        PlayMode.LOOP -> loopBlock
        PlayMode.RESULT -> editor.cut.nextPlayed(i, skipRemoved = true)
        PlayMode.ALL -> editor.cut.nextPlayed(i, skipRemoved = false)
    }

    /** Moves the playhead with the video and jumps where the cut doesn't go on in the file. */
    private suspend fun followVideo(pl: VideoPlayer, start: Int) {
        var block = start
        val loopBlock = start
        while (scope.isActive) {
            delay(16)
            val cut = editor.cut
            if (block >= cut.size) break
            val seg = cut[block]
            val src = pl.source
            val f = editor.table(src).frameAt(pl.positionMs * 1000)
            val ended = pl.ended
            if (src == seg.source && f in seg.first..seg.last && !ended) {
                editor.seek(FramePos(src, f), block)
                continue
            }
            // Past the block: go on with the next one, seeking unless it follows in the file.
            val next = nextBlock(block, loopBlock)
            if (next < 0) {
                editor.seek(FramePos(seg.source, seg.last), block)
                break
            }
            val n = cut[next]
            block = next
            if (!(seg.continuedBy(n) && src == n.source && f in n.first..n.last) || ended) {
                pl.seekTo(n.source, midMs(FramePos(n.source, n.first)))
                if (ended) pl.play()
            }
            editor.seek(FramePos(n.source, n.first), next)
        }
        stopPlaying()
    }

    private suspend fun playAnim(start: Int) {
        var block = start
        val loopBlock = start
        var p = editor.current
        while (scope.isActive) {
            val t0 = uptimeMillis()
            val img = withContext(animThread) { decodeAnim(p) } ?: break
            animFrame = img
            editor.seek(p, block)
            val delayMs = (editor.table(p.source).spanUs(p.frame, p.frame) / 1000).coerceAtLeast(20)
            val cut = editor.cut
            if (block >= cut.size) break
            val seg = cut[block]
            p = if (p.frame < seg.last) {
                FramePos(p.source, p.frame + 1)
            } else {
                val next = nextBlock(block, loopBlock)
                if (next < 0) break
                block = next
                FramePos(cut[next].source, cut[next].first)
            }
            delay((delayMs - (uptimeMillis() - t0)).coerceAtLeast(0))
        }
        playing = false
    }

    fun release() {
        stopPlaying()
        player?.release()
        val d = decoder
        decoder = null
        // The screen's scope may be gone already; the decoder is closed on its own thread.
        if (d != null) CoroutineScope(animThread).launch { d.close() }
    }
}
