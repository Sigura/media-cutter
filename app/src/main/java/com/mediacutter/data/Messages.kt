package com.mediacutter.data

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** A message at the bottom of the screen, never a dialog (Media Viewer README §3.5). */
data class UiMessage(
    val text: String,
    val actionLabel: String? = null,
    val long: Boolean = false,
    val onAction: (() -> Unit)? = null,
    val onDismiss: (() -> Unit)? = null,
)

class Messages {
    private val _flow = MutableSharedFlow<UiMessage>(extraBufferCapacity = 16)
    val flow: SharedFlow<UiMessage> = _flow.asSharedFlow()

    fun show(m: UiMessage) {
        _flow.tryEmit(m)
    }

    fun show(text: String) = show(UiMessage(text))
}

/** Why a save failed, as a short phrase for a message; the error code itself goes to the log. */
@OptIn(UnstableApi::class)
fun exportErrorText(code: Int): String = when (code) {
    ExportException.ERROR_CODE_IO_FILE_NOT_FOUND -> "the file is gone"
    ExportException.ERROR_CODE_IO_NO_PERMISSION -> "the file can't be read"
    ExportException.ERROR_CODE_DECODER_INIT_FAILED -> "no decoder is free; close other video apps and try again"
    ExportException.ERROR_CODE_DECODING_FAILED -> "the video or its sound can't be decoded"
    ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "this device can't decode its video or sound"
    ExportException.ERROR_CODE_ENCODER_INIT_FAILED -> "the encoder couldn't start; close other video apps and try again"
    ExportException.ERROR_CODE_ENCODING_FAILED -> "the encoder failed"
    ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED -> "this device can't encode a video of this size or format"
    ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED -> "processing the picture failed"
    ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED -> "processing the sound failed"
    ExportException.ERROR_CODE_MUXING_FAILED, ExportException.ERROR_CODE_MUXING_TIMEOUT -> "writing the file failed"
    else -> if (code in 2000..2999) "the file can't be read" else "an unexpected error"
}

/** Why the preview can't play, as a sentence; the error code itself goes to the log. */
fun playbackErrorText(code: Int): String = when (code) {
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "The file is gone."
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "The file can't be read."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "The file is damaged."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "This file's format can't be played."
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ->
        "No video decoder is free. Close other video apps and try again."
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This video is too large for this device's decoder."
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "This device can't decode this video."
    PlaybackException.ERROR_CODE_DECODING_FAILED -> "The video can't be decoded."
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> "The sound can't be played."
    else -> if (code in 2000..2999) "The file can't be read." else "This device can't play this video."
}
