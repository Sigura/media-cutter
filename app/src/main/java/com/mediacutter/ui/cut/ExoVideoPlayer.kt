package com.mediacutter.ui.cut

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import com.mediacutter.BuildConfig
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.playbackErrorText
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.FrameTable
import java.io.File

/** The preview's [VideoPlayer]: one ExoPlayer over the source files, with the FFmpeg extension's decoders. */
@OptIn(UnstableApi::class)
class ExoVideoPlayer(context: Context, files: List<File>, listener: VideoPlayer.Listener) : VideoPlayer {
    private val player: ExoPlayer = run {
        val renderers = DefaultRenderersFactory(context).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        ExoPlayer.Builder(context, renderers)
            .setLoadControl(DefaultLoadControl.Builder().setTargetBufferBytes(PREVIEW_BUFFER_BYTES).build())
            .build().apply {
                setMediaItems(files.map { MediaItem.fromUri(Uri.fromFile(it)) })
                addListener(object : Player.Listener {
                    override fun onPlayerError(e: PlaybackException) {
                        Log.w(TAG, "Preview error ${e.errorCodeName}", e)
                        listener.onError(playbackErrorText(e.errorCode))
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) listener.onReady()
                    }
                })
                if (BuildConfig.DEBUG) setVideoFrameMetadataListener(::checkShownFrame)
                prepare()
            }
    }

    override val buffering: Boolean get() = player.playbackState == Player.STATE_BUFFERING
    override val ended: Boolean get() = player.playbackState == Player.STATE_ENDED
    override val source: Int get() = player.currentMediaItemIndex
    override val positionMs: Long get() = player.currentPosition

    override fun seekTo(source: Int, ms: Long) = player.seekTo(source, ms)
    override fun play() = player.play()
    override fun pause() = player.pause()
    override fun add(file: File) = player.addMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
    override fun release() = player.release()

    private class Requested(val pos: FramePos, val table: FrameTable)

    /** Debug builds: the frame a paused seek asked for, checked against the frame rendered next. */
    @Volatile
    private var requested: Requested? = null

    override fun expectFrame(pos: FramePos, table: FrameTable) {
        if (BuildConfig.DEBUG) requested = Requested(pos, table)
    }

    /**
     * Debug builds, on the playback thread: logs when the frame shown after a seek isn't the one the
     * frame table names (the table comes from the platform extractor, the player has its own).
     */
    private fun checkShownFrame(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        val r = requested ?: return
        requested = null
        val shown = r.table.frameAt(presentationTimeUs)
        if (shown != r.pos.frame) {
            Log.w(TAG, "Preview shows frame $shown at $presentationTimeUs µs for frame ${r.pos.frame} of source ${r.pos.source}")
        }
    }

    @Composable
    override fun Surface(modifier: Modifier) {
        AndroidView(factory = { ctx -> VideoView(ctx).also { it.player = player } }, modifier = modifier, onRelease = { it.player = null })
    }
}

/**
 * Read-ahead of the preview player. The default for a video is up to 144 MB in the Java heap, which a
 * high-bitrate video fills while thumbnails and scene analysis need it too (OutOfMemoryError in Media Viewer).
 */
private const val PREVIEW_BUFFER_BYTES = 32 * 1024 * 1024
