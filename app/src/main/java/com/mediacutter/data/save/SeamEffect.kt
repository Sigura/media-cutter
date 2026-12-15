package com.mediacutter.data.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.opengl.GLES20
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.Seams
import java.io.File
import kotlin.math.abs

/**
 * *Smooth seams* of a video save ([Seams]): adds the faded difference of the seam before the clip
 * to its first frames and that of the seam after it to its last frames. The differences are
 * pictures ([Seams.residual]) at a reduced size; a seam whose ends differ by [Seams.MAX_DIFF] or
 * more has none and is left as it is. Frames are told apart by their time from the clip's first
 * frame, within [toleranceUs]. HDR output is left alone: the differences are SDR values.
 */
@OptIn(UnstableApi::class)
class SeamEffect(
    private val fades: List<Seams.ClipFade>,
    private val before: Bitmap?,
    private val after: Bitmap?,
    private val toleranceUs: Long,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(useHdr)

    private inner class Program(private val hdr: Boolean) : BaseGlShaderProgram(hdr, 1) {
        private val program = GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
        private var beforeTex = -1
        private var afterTex = -1
        private var firstUs = C.TIME_UNSET

        override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            if (firstUs == C.TIME_UNSET) firstUs = presentationTimeUs
            val rel = presentationTimeUs - firstUs
            var wBefore = 0f
            var wAfter = 0f
            if (!hdr) {
                for (f in fades) {
                    if (abs(f.relUs - rel) > toleranceUs) continue
                    if (f.afterSeam && before != null) wBefore = f.weight
                    if (!f.afterSeam && after != null) wAfter = f.weight
                }
            }
            if (wBefore != 0f && beforeTex < 0) beforeTex = GlUtil.createTexture(before!!)
            if (wAfter != 0f && afterTex < 0) afterTex = GlUtil.createTexture(after!!)
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            // An unused sampler still needs a texture bound; the input one does, at weight 0.
            program.setSamplerTexIdUniform("uBefore", if (beforeTex >= 0) beforeTex else inputTexId, 1)
            program.setSamplerTexIdUniform("uAfter", if (afterTex >= 0) afterTex else inputTexId, 2)
            program.setFloatUniform("uWeightBefore", wBefore)
            program.setFloatUniform("uWeightAfter", wAfter)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        override fun flush() {
            super.flush()
            firstUs = C.TIME_UNSET
        }

        override fun release() {
            super.release()
            program.delete()
            if (beforeTex >= 0) GlUtil.deleteTexture(beforeTex)
            if (afterTex >= 0) GlUtil.deleteTexture(afterTex)
        }
    }

    companion object {
        /** Width of the difference pictures: a seam's difference is smooth, so a small one does. */
        private const val RESIDUAL_WIDTH = 480

        private const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTexCoords;
void main() {
  gl_Position = aFramePosition;
  vTexCoords = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

        // A bitmap's first row is uploaded at t = 0, the bottom here: the differences are read flipped.
        private const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform sampler2D uBefore;
uniform sampler2D uAfter;
uniform float uWeightBefore;
uniform float uWeightAfter;
varying vec2 vTexCoords;
void main() {
  vec4 c = texture2D(uTexSampler, vTexCoords);
  vec2 flipped = vec2(vTexCoords.x, 1.0 - vTexCoords.y);
  vec3 d = uWeightBefore * (texture2D(uBefore, flipped).rgb - 0.5) + uWeightAfter * (texture2D(uAfter, flipped).rgb - 0.5);
  gl_FragColor = vec4(clamp(c.rgb + d, 0.0, 1.0), c.a);
}
"""

        /**
         * The difference picture of a seam from frame [a] to frame [b], or null when the two differ
         * too much to fade. Frames are read as stored, without the file's rotation, as Transformer's
         * effects see them.
         */
        fun residual(sources: List<File>, tables: List<FrameTable>, a: FramePos, b: FramePos): Bitmap? {
            val pa = frame(sources[a.source], tables[a.source], a.frame) ?: return null
            val pb = frame(sources[b.source], tables[b.source], b.frame) ?: return null
            val (w, h, pixA) = pa
            if (pb.first != w || pb.second != h) return null
            val pixB = pb.third
            if (Seams.meanDiff(pixA, pixB) >= Seams.MAX_DIFF) return null
            return Bitmap.createBitmap(Seams.residual(pixA, pixB), w, h, Bitmap.Config.ARGB_8888)
        }

        private fun frame(file: File, t: FrameTable, frame: Int): Triple<Int, Int, IntArray>? {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(file.path)
                val us = t.baseUs + t.timeUs(frame)
                val full = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
                val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                // Assumed: the retriever's picture is rotated for display, effects see it unrotated (**verify**).
                val upright = if (rotation != 0) {
                    Bitmap.createBitmap(full, 0, 0, full.width, full.height, Matrix().apply { postRotate(-rotation.toFloat()) }, true)
                } else {
                    full
                }
                val w = minOf(RESIDUAL_WIDTH, upright.width)
                val h = maxOf(1, upright.height * w / upright.width)
                val small = Bitmap.createScaledBitmap(upright, w, h, true)
                val px = IntArray(w * h)
                small.getPixels(px, 0, w, 0, 0, w, h)
                return Triple(w, h, px)
            } catch (e: RuntimeException) {
                // The seam is then saved as it is.
                Log.w("SeamEffect", "No frame $frame of ${file.path} for a seam", e)
                return null
            } finally {
                r.release()
            }
        }
    }
}
