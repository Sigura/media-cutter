package com.mediacutter.ui.cut

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.FrameTable
import java.io.File

/** The platform player behind the preview of a video: one item per source file. */
interface VideoPlayer {
    /** Still loading after a seek. */
    val buffering: Boolean
    /** Played to the end of the last item. */
    val ended: Boolean
    /** The item playing. */
    val source: Int
    val positionMs: Long

    fun seekTo(source: Int, ms: Long)
    fun play()
    fun pause()
    fun add(file: File)
    fun release()

    /** Debug builds may check that the frame shown after this paused seek is [pos] in [table]. */
    fun expectFrame(pos: FramePos, table: FrameTable) {}

    @Composable
    fun Surface(modifier: Modifier)

    interface Listener {
        fun onReady()
        fun onError(text: String)
    }

    fun interface Factory {
        fun create(files: List<File>, listener: Listener): VideoPlayer
    }
}
