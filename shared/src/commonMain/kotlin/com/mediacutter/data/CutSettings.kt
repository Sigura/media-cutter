package com.mediacutter.data

import com.mediacutter.domain.DatasetClips
import com.mediacutter.domain.Quality

/** How a video is saved (todo §13.1). */
enum class SaveMode { EXACT, KEYFRAMES }

data class CutSettings(
    /** Scene sensitivity 0..1 (0.5 = the detector's rules as written). */
    val sensitivity: Float = 0.5f,
    /** Longest group in seconds; 0 = off. */
    val limitSec: Double = 5.0,
    /** Shortest group in seconds; 0 = off. */
    val minSec: Double = 0.0,
    val hideRemoved: Boolean = false,
    val saveMode: SaveMode = SaveMode.EXACT,
    /** Bitrate of an *Exact* save against the source's. */
    val quality: Quality = Quality.SAME,
    /** *Dataset clips*: frames per window at 24 fps, and windows kept per file (0 = all). */
    val clipFrames: Int = DatasetClips.FRAMES,
    val clipsPerFile: Int = DatasetClips.PER_FILE,
    /** *Combine* writes HEVC instead of H.264 (when the device has an encoder). */
    val hevc: Boolean = false,
    /** *Combine* writes GIFs with lossy LZW (smaller, a little noisier). */
    val lossyGif: Boolean = false,
)
