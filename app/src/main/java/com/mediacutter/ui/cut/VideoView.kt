package com.mediacutter.ui.cut

import android.content.Context
import android.view.Gravity
import android.view.TextureView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout

/**
 * The editor's video picture, fitted and centred (from Media Viewer's slideshow): a TextureView,
 * which draws in the Compose layout like any view.
 */
@OptIn(UnstableApi::class)
class VideoView(context: Context) : FrameLayout(context), Player.Listener {
    private val texture = TextureView(context)
    private val frame = AspectRatioFrameLayout(context).apply {
        setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    var player: Player? = null
        set(p) {
            if (field === p) return
            field?.let { old ->
                old.removeListener(this)
                old.clearVideoTextureView(texture)
            }
            field = p
            p?.let {
                it.setVideoTextureView(texture)
                it.addListener(this)
                onVideoSizeChanged(it.videoSize)
            }
        }

    init {
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.width > 0 && videoSize.height > 0) {
            frame.setAspectRatio(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
        }
    }
}
