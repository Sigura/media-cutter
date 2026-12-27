package com.mediacutter.ui.cut

import androidx.compose.ui.input.key.KeyEvent

// AWT reports no repeat count, so a held key reads as new presses.
actual val KeyEvent.isRepeat: Boolean get() = false
