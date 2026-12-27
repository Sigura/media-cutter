package com.mediacutter.data.save

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mediacutter.data.media.AnimInfo
import com.mediacutter.data.media.Probed
import com.mediacutter.domain.CombinePlan
import com.mediacutter.domain.Cut
import com.mediacutter.domain.FrameTable
import java.io.File

/** One save in progress, shown over the editor and the home screen. */
@Stable
class SaveTask(val name: String, private val onCancel: () -> Unit) {
    /** 0..1, or null while the writer can't tell. */
    var progress by mutableStateOf<Float?>(null)
        set

    /** Still getting ready (reading seam frames, starting the encoder): nothing is written yet. */
    var preparing by mutableStateOf(false)
        set

    fun cancel() = onCancel()
}

/** What to save: a snapshot of the editor taken on the main thread. */
data class SaveRequest(
    val sources: List<File>,
    val tables: List<FrameTable>,
    /** Per source, null for a video. */
    val anims: List<AnimInfo?>,
    val cut: Cut,
    /** *No quality loss* (videos only). */
    val keyframes: Boolean,
    val replaceOriginal: Boolean,
    /** The folder the result goes to. */
    val dir: File,
    /** The bitrate a re-encoded video asks for; null leaves it to the encoder. */
    val videoBitrate: Int? = null,
    /** A source has a sound track. */
    val hasSound: Boolean = false,
    /** The result has no sound track. */
    val withoutSound: Boolean = false,
    /** Animations: fade the jumps next to duplicated blocks ([Seams]). */
    val smoothSeams: Boolean = false,
    /** Set for one file of *Each kept block as its own file*: named `name.cut-NN.ext`. */
    val part: SavePart? = null,
)

/** File [index] (from 1) of a save split by kept blocks; the number is padded to [digits]. */
data class SavePart(val index: Int, val digits: Int)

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
