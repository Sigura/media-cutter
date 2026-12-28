package com.mediacutter.data.media

import androidx.compose.ui.graphics.ImageBitmap

/** [canvas] (unpremultiplied ARGB, [w]×[h]) as an image; [reuse], an earlier result of the same size not on screen, may be written over. */
expect fun argbImage(canvas: IntArray, w: Int, h: Int, reuse: ImageBitmap? = null): ImageBitmap

/** [canvas] (unpremultiplied ARGB, [w]×[h]) scaled to [tw]×[th], filtered. */
expect fun scaledArgbImage(canvas: IntArray, w: Int, h: Int, tw: Int, th: Int): ImageBitmap
