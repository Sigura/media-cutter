package com.mediacutter.data.save

import com.mediacutter.data.anim.ApngInput
import com.mediacutter.data.anim.ApngWriter
import com.mediacutter.data.anim.FadedCanvases
import com.mediacutter.data.anim.FileSource
import com.mediacutter.data.anim.GifInput
import com.mediacutter.data.anim.GifWriter
import com.mediacutter.data.anim.WebpEncoder
import com.mediacutter.data.anim.WebpInput
import com.mediacutter.data.anim.WebpWriter
import com.mediacutter.data.anim.WriteProgress
import com.mediacutter.data.media.AnimCanvases
import com.mediacutter.data.media.AnimInfo
import com.mediacutter.data.media.AnimKind
import com.mediacutter.domain.Fade
import com.mediacutter.domain.FramePos
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/** Writes the [frames] of an animated cut to [part] with the GIF / WebP / APNG writers (todo §13.2). Blocking. */
fun writeAnimated(
    files: List<File>, infos: List<AnimInfo>, kind: AnimKind, frames: List<FramePos>, fades: Map<Int, Fade>, part: File, progress: WriteProgress,
    webp: WebpEncoder,
) {
    val srcs = files.map { FileSource(it) }
    try {
        AnimCanvases(files, infos).use { decoded ->
            val canvases = if (fades.isEmpty()) decoded else FadedCanvases(decoded)
            when (kind) {
                AnimKind.GIF -> {
                    val inputs = srcs.mapIndexed { i, s -> GifInput(s, infos[i].gif!!) }
                    BufferedOutputStream(FileOutputStream(part)).use { GifWriter.write(inputs, GifWriter.plan(inputs, frames, fades), canvases, it, progress) }
                }
                AnimKind.WEBP -> {
                    val inputs = srcs.mapIndexed { i, s -> WebpInput(s, infos[i].webp!!) }
                    WebpWriter.write(inputs, WebpWriter.plan(inputs, frames, fades), canvases, webp, part, progress)
                }
                AnimKind.APNG -> {
                    val inputs = srcs.mapIndexed { i, s -> ApngInput(s, infos[i].apng!!) }
                    BufferedOutputStream(FileOutputStream(part)).use { ApngWriter.write(inputs, ApngWriter.plan(inputs, frames, fades), canvases, it, progress) }
                }
            }
        }
    } finally {
        srcs.forEach { it.close() }
    }
}
