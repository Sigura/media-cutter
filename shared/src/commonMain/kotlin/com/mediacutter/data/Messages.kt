package com.mediacutter.data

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
