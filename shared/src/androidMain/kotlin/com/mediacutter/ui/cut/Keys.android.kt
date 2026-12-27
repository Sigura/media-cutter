package com.mediacutter.ui.cut

import androidx.compose.ui.input.key.KeyEvent

actual val KeyEvent.isRepeat: Boolean get() = nativeKeyEvent.repeatCount > 0
